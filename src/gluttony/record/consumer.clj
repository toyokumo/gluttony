(ns gluttony.record.consumer
  (:require
   [clojure.core.async :as a]
   [clojure.string :as str]
   [clojure.tools.logging :as log]
   [gluttony.protocols :as p])
  (:import
   (gluttony.protocols
    ISqsClient)))

(defn- warn-error
  "Logs an error returned from the client as a warning.
   The error is a Throwable or data like an anomaly map. It depends on the client."
  [error message]
  (if (instance? Throwable error)
    (log/warn error message)
    (log/warn (str message " error:" (pr-str error)))))

(defn- stopped?
  "Returns true if the consumer is stopped.
   stop-chan is a promise-chan, which keeps returning the value once -stop puts it."
  [stop-chan]
  (some? (a/poll! stop-chan)))

(defn- heartbeat*
  "When heartbeat parameter is set, a heartbeat process start after the first heartbeat"
  [{:keys [client queue-url heartbeat heartbeat-timeout visibility-timeout-in-heartbeat heartbeat-stop-chan]} p message]
  (when heartbeat
    (let [heartbeat-msecs (* heartbeat 1000)
          start (System/currentTimeMillis)]
      (a/go-loop []
        (let [[_ port] (a/alts! [heartbeat-stop-chan (a/timeout heartbeat-msecs)] :priority true)]
          (when (and (not= heartbeat-stop-chan port)
                     (not (realized? p))
                     (< (long (/ (- (System/currentTimeMillis) start) 1000)) heartbeat-timeout))
            (log/debugf "message-id:%s heartbeat" (p/get-message-id client message))
            (let [res (p/change-message-visibility client {:queue-url queue-url
                                                           :receipt-handle (p/get-recipient-handle client message)
                                                           :visibility-timeout visibility-timeout-in-heartbeat})]
              ;; Does not wait for the result in the loop so as to keep the interval of heartbeats.
              (a/go
                (let [{:keys [error]} (a/<! res)]
                  ;; An error is expected if the message is deleted or released in the meantime.
                  (when (and error (not (realized? p)))
                    (warn-error error (format "message-id:%s could not extend the visibility timeout by heartbeat."
                                              (p/get-message-id client message)))))))
            (recur)))))))

(def ^:private release-timeout-msecs
  "How long -stop waits for the unconsumed messages to be released."
  10000)

;; Messages which are received but not passed to the consume function yet are kept in the
;; `unconsumed` atom of the consumer, as a map of the promise of a message to the message.
;; Whoever removes a message from the map owns it: a worker which consumes it, or -stop
;; (or a receiver, if it received the message after -stop) which releases it.
;; That makes sure that each message is either consumed or released, never both and never neither.

(defn- claim!
  "Removes the message from the unconsumed messages.
   Returns true if the caller removed it, which means that the caller owns the message."
  [unconsumed {:keys [promise]}]
  (let [[old _] (swap-vals! unconsumed dissoc promise)]
    (contains? old promise)))

;; What -stop waits for is kept in the `in-progress` atom of the consumer, only when :stop-timeout-ms is positive.
;; It is a map of a key to a description for the log. There are three types of keys.
;; [:consume promise] - until the consume function returns.
;; [:request promise] - until the request of respond or raise, whichever is called first, is completed.
;; [:receiver i]      - until the receiver finishes, after it released the messages received after -stop.

(defn- begin!
  [{:keys [in-progress stop-timeout-ms]} description & ks]
  (when (pos? (or stop-timeout-ms 0))
    (swap! in-progress into (map #(vector % description)) ks)))

(defn- end!
  [{:keys [in-progress]} & ks]
  (when in-progress
    (apply swap! in-progress dissoc ks)))

(defn- wait-for-in-progress
  "Blocks until nothing is in progress, stop-timeout-ms at most."
  [{:keys [in-progress stop-timeout-ms]}]
  ;; nanoTime is not affected by changes of the system clock.
  (let [start (System/nanoTime)
        elapsed-msecs #(quot (- (System/nanoTime) start) 1000000)]
    (while (and (seq @in-progress)
                (< (elapsed-msecs) (or stop-timeout-ms 0)))
      (Thread/sleep 50))
    (when-let [left (seq (distinct (vals @in-progress)))]
      (log/warnf "The consumer is stopped without waiting any more because %s msecs passed. in progress:%s"
                 stop-timeout-ms (pr-str left)))))

(defn- release-message
  "Makes a message which is received but will never be consumed visible again immediately,
   so that it can be received without waiting for its visibility timeout.
   The caller must own the message. See claim!.
   Returns a channel which is closed when the request is completed."
  [{:keys [client queue-url]} {:keys [message promise]}]
  ;; stops the heartbeat of the message
  (deliver promise :release)
  (a/go
    (let [message-id (p/get-message-id client message)
          {:keys [error]} (a/<! (p/change-message-visibility client {:queue-url queue-url
                                                                     :receipt-handle (p/get-recipient-handle client message)
                                                                     :visibility-timeout 0}))]
      (if error
        (warn-error error (format "message-id:%s could not be released. It stays invisible until its visibility timeout."
                                  message-id))
        (log/debugf "message-id:%s is released" message-id)))))

(defn- start-receivers
  [{:as consumer
    :keys [client
           queue-url
           num-receivers
           receive-limit
           long-polling-duration
           exceptional-poll-delay-ms
           message-chan
           receiver-enabled
           stop-chan
           unconsumed]}]
  (let [req {:queue-url queue-url
             :max-number-of-messages receive-limit
             :wait-time-seconds long-polling-duration}]
    (dotimes [i num-receivers]
      (begin! consumer (str "receiver " i) [:receiver i])
      (a/go-loop []
        (when-not (when (stopped? stop-chan)
                    (end! consumer [:receiver i])
                    true)
          (if @receiver-enabled
            (let [{:keys [messages error] :as res} (or (a/<! (p/receive-message client req))
                                                       ;; The channel is closed without a result.
                                                       ;; Handle it as an error so as not to call
                                                       ;; receive-message again without any delay.
                                                       {:messages nil :error {:type :no-result}})]
              (log/debugf "receiver %s receives %s" i res)
              ;; There are three cases.
              ;; 1. Some messages are received: pass them to workers through the message-chan.
              ;; 2. An error occurred: wait for a while so as not to keep calling a failing API.
              ;; 3. No message is received (long polling timed out): receive again immediately.
              (cond
                (seq messages)
                ;; The promise is delivered when the message is responded, raised or released.
                ;; It tells the heartbeat of the message to stop.
                (let [with-promise (mapv #(hash-map :message % :promise (promise)) messages)]
                  ;; Registers the messages as unconsumed before anything else,
                  ;; so that -stop can release them wherever they are.
                  (swap! unconsumed into (map (juxt :promise identity)) with-promise)
                  (if (stopped? stop-chan)
                    ;; The consumer was stopped during the long polling.
                    ;; -stop may have finished before the messages were registered,
                    ;; so release the ones which it did not take.
                    (doseq [ch (mapv #(release-message consumer %)
                                     (filterv #(claim! unconsumed %) with-promise))]
                      (a/<! ch))
                    (do
                      ;; Heartbeats start before the messages are put into the message-chan,
                      ;; because they may wait in its buffer longer than the visibility timeout.
                      (doseq [{:keys [message promise]} with-promise]
                        (heartbeat* consumer promise message))
                      ;; Puts the messages one by one. It parks while the buffer is full,
                      ;; which keeps the receiver from receiving more than workers can consume.
                      ;; It gives up when the consumer is stopped. The messages which are not
                      ;; put yet are released by -stop because they are registered as unconsumed.
                      (loop [[m & more] with-promise]
                        (when m
                          (let [[_ port] (a/alts! [stop-chan [message-chan m]] :priority true)]
                            (when (= message-chan port)
                              (recur more))))))))

                error
                (do
                  ;; An error is expected if the client is stopped during the long polling.
                  (when-not (stopped? stop-chan)
                    (warn-error error (format "receiver %s could not receive messages. It retries in %s msecs."
                                              i exceptional-poll-delay-ms)))
                  ;; Wakes up immediately when the consumer is stopped.
                  (a/alts! [stop-chan (a/timeout exceptional-poll-delay-ms)] :priority true))))
            ;; Receivers are disabled by -disable-receivers.
            ;; Check once a second whether they are enabled again or the consumer is stopped.
            (a/alts! [stop-chan (a/timeout 1000)] :priority true))
          (recur))))))

(defn- respond*
  [{:as consumer :keys [client queue-url consume-chan]} p message]
  ;; deliver returns nil if the promise is already delivered, so only one caller sees true
  ;; even if respond and raise are called at the same time.
  (let [first-call? (some? (deliver p :respond))]
    (a/go
      (when (and consume-chan
                 first-call?)
        ;; takes a sign and make a space in which next consume can work
        (a/<! consume-chan)
        (log/debugf "takes a sign of message-id:%s" (p/get-message-id client message)))
      (let [{:keys [error] :as res} (a/<! (p/delete-message client {:queue-url queue-url
                                                                    :receipt-handle (p/get-recipient-handle client message)}))]
        (when error
          (warn-error error (format "message-id:%s could not be deleted. It will be received again after its visibility timeout."
                                    (p/get-message-id client message))))
        (when first-call?
          (end! consumer [:request p]))
        res))))

(defn- raise*
  [{:as consumer :keys [client queue-url consume-chan]} p message & [retry-delay]]
  ;; deliver returns nil if the promise is already delivered, so only one caller sees true
  ;; even if respond and raise are called at the same time.
  (let [first-call? (some? (deliver p :raise))]
    (a/go
      (when (and consume-chan
                 first-call?)
        ;; takes a sign and make a space in which next consume can work
        (a/<! consume-chan)
        (log/debugf "takes a sign of message-id:%s" (p/get-message-id client message)))
      (let [retry-delay (or retry-delay 0)
            {:keys [error] :as res} (a/<! (p/change-message-visibility client {:queue-url queue-url
                                                                               :receipt-handle (p/get-recipient-handle client message)
                                                                               :visibility-timeout retry-delay}))]
        (when error
          (warn-error error (format "message-id:%s could not change its visibility timeout to %s. It will be received again after its current visibility timeout."
                                    (p/get-message-id client message) retry-delay)))
        (when first-call?
          (end! consumer [:request p]))
        res))))

(defn- start-workers
  [{:as consumer :keys [consume
                        num-workers
                        message-chan
                        consume-chan
                        stop-chan
                        unconsumed]}]
  (dotimes [i num-workers]
    (a/go-loop []
      (when consume-chan
        ;; puts a sign which show a worker is now processing a message
        (a/>! consume-chan :consuming))
      ;; Workers take nothing after the consumer is stopped.
      (let [[v port] (a/alts! [stop-chan message-chan] :priority true)]
        (when (and (= message-chan port) v)
          ;; A take from the message-chan may have been committed just before the consumer is
          ;; stopped, and -stop may have already taken the message to release it.
          ;; So the worker consumes the message only if it gets the ownership.
          ;; It must be in progress before the claim. Otherwise -stop could miss the message.
          (begin! consumer (p/get-message-id (:client consumer) (:message v))
                  [:consume (:promise v)] [:request (:promise v)])
          (if-not (claim! unconsumed v)
            (end! consumer [:consume (:promise v)] [:request (:promise v)])
            (let [{:keys [message promise]} v
                  respond (partial respond* consumer promise message)
                  raise (partial raise* consumer promise message)]
              (log/debugf "worker %s takes %s" i message)
              ;; The consume function may block, so it runs in another thread, not in the go block.
              ;; The worker waits for it to return, so that num-workers limits the number of
              ;; consume functions running at the same time.
              (a/<! (a/thread
                      (try
                        (consume message respond raise)
                        (catch Throwable e
                          (log/errorf e "The consume function threw an exception for message-id:%s. The message is raised."
                                      (p/get-message-id (:client consumer) message))
                          (raise)))))
              (end! consumer [:consume promise])))
          (recur))))))

(defrecord Consumer
  [queue-url
   consume
   client
   num-workers
   num-receivers
   message-channel-size
   receive-limit
   consume-limit
   long-polling-duration
   exceptional-poll-delay-ms
   message-chan
   consume-chan
   heartbeat
   heartbeat-timeout
   visibility-timeout-in-heartbeat
   receiver-enabled
   stop-chan
   unconsumed
   stop-timeout-ms
   heartbeat-stop-chan
   in-progress]
  p/IConsumer
  (-start [this]
    (let [this (assoc this
                      :message-chan (a/chan message-channel-size)
                      :consume-chan (when (pos? consume-limit)
                                      (a/chan consume-limit))
                      :stop-chan (a/promise-chan)
                      :unconsumed (atom {})
                      :heartbeat-stop-chan (a/promise-chan)
                      :in-progress (atom {}))]
      (start-workers this)
      (start-receivers this)
      this))
  (-stop [this]
    ;; The order matters.
    ;; 1. The stop-chan must be the first. A closed channel keeps returning its buffered values,
    ;;    so workers would go on consuming them if the message-chan were closed before
    ;;    they know the consumer is stopped. Receivers which register messages after this
    ;;    see that the consumer is stopped and release the messages by themselves.
    (when stop-chan
      ;; wakes up every process waiting on the stop-chan
      (a/put! stop-chan true))
    ;; 2. Wakes up the workers waiting for a space of the consume-chan. They see the stop-chan next.
    (when consume-chan
      (a/close! consume-chan))
    (when message-chan
      (a/close! message-chan))
    ;; 3. Takes all the unconsumed messages at once, wherever they are: in the buffer of the
    ;;    message-chan, held by a receiver or just taken by a worker. Then releases them and
    ;;    waits for the completion while the client is still available.
    (when unconsumed
      (let [[messages _] (reset-vals! unconsumed {})
            releases (mapv #(release-message this %) (vals messages))
            all-released (a/go
                           (doseq [ch releases]
                             (a/<! ch)))
            timeout (a/timeout release-timeout-msecs)]
        ;; The heartbeats of messages in progress continue in the meantime.
        (wait-for-in-progress this)
        (a/put! heartbeat-stop-chan true)
        (a/alts!! [all-released timeout])))
    ;; 4. The client must be the last because releasing messages needs it.
    (when client
      (p/stop client)))
  (-enable-receivers [this]
    (update this :receiver-enabled (fn [atm]
                                     (reset! atm true)
                                     atm)))
  (-disable-receivers [this]
    (update this :receiver-enabled (fn [atm]
                                     (reset! atm false)
                                     atm))))

(defn new-consumer
  [{:as m :keys [queue-url
                 consume
                 client
                 num-workers
                 num-receivers
                 message-channel-size
                 receive-limit
                 consume-limit
                 long-polling-duration
                 exceptional-poll-delay-ms
                 stop-timeout-ms
                 heartbeat
                 heartbeat-timeout
                 visibility-timeout-in-heartbeat]}]
  {:pre [(not (str/blank? queue-url))
         (ifn? consume)
         (instance? ISqsClient client)
         (pos? num-workers)
         (pos? num-receivers)
         (pos? message-channel-size)
         (<= 1 receive-limit 10)
         (<= 0 consume-limit 1024)
         (<= 0 long-polling-duration 20)
         (pos? exceptional-poll-delay-ms)
         ;; nil is the same as 0
         (or (nil? stop-timeout-ms) (nat-int? stop-timeout-ms))
         (or (= nil heartbeat heartbeat-timeout)
             (and (integer? heartbeat) (integer? heartbeat-timeout)
                  (<= 1 heartbeat 43199) (<= 2 heartbeat-timeout 43200)
                  (< heartbeat heartbeat-timeout)))
         (or (nil? heartbeat)
             (and (integer? visibility-timeout-in-heartbeat)
                  (< heartbeat visibility-timeout-in-heartbeat)))]}
  (map->Consumer m))
