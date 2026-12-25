(ns gluttony.record.consumer-test
  (:require
   [clojure.core.async :as a]
   [clojure.core.async.impl.dispatch :as dispatch]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [clojure.tools.logging.test :refer [logged? the-log with-log]]
   [gluttony.protocols :as p]
   [gluttony.record.consumer :as consumer :refer [new-consumer]]
   [gluttony.test-helper :refer [client test-client-fixture]])
  (:import
   (java.util.concurrent
    CountDownLatch
    ExecutorService
    Executors)))

(use-fixtures :once test-client-fixture)

(deftest new-consumer-test
  (testing "Check pre condition work"
    (is (thrown? AssertionError
          (new-consumer {:queue-url ""
                         :consume (fn [_ _ _])
                         :client client
                         :num-workers 1
                         :num-receivers 1
                         :message-channel-size 10
                         :receive-limit 10
                         :consume-limit 0
                         :long-polling-duration 10
                         :exceptional-poll-delay-ms 1000}))
        "queue-url must not be blank")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume "foo"
                         :client client
                         :num-workers 1
                         :num-receivers 1
                         :message-channel-size 10
                         :receive-limit 1
                         :consume-limit 0
                         :long-polling-duration 10
                         :exceptional-poll-delay-ms 1000}))
        "consume must be a function")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume (fn [_ _ _])
                         :client {}
                         :num-workers 1
                         :num-receivers 1
                         :message-channel-size 10
                         :receive-limit 10
                         :consume-limit 0
                         :long-polling-duration 10
                         :exceptional-poll-delay-ms 1000}))
        "client must be a instance of ISqsClient")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume (fn [_ _ _])
                         :client client
                         :num-workers 0
                         :num-receivers 1
                         :message-channel-size 10
                         :receive-limit 10
                         :consume-limit 0
                         :long-polling-duration 10
                         :exceptional-poll-delay-ms 1000}))
        "num-workers must be a positive value")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume (fn [_ _ _])
                         :client client
                         :num-workers 1
                         :num-receivers 0
                         :message-channel-size 10
                         :receive-limit 10
                         :consume-limit 0
                         :long-polling-duration 10
                         :exceptional-poll-delay-ms 1000}))
        "num-receivers must be a positive value")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume (fn [_ _ _])
                         :client client
                         :num-workers 1
                         :num-receivers 1
                         :message-channel-size 0
                         :receive-limit 10
                         :consume-limit 0
                         :long-polling-duration 10
                         :exceptional-poll-delay-ms 1000}))
        "message-channel-size must be a positive value")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume (fn [_ _ _])
                         :client client
                         :num-workers 1
                         :num-receivers 1
                         :message-channel-size 10
                         :receive-limit 11
                         :consume-limit 0
                         :long-polling-duration 10
                         :exceptional-poll-delay-ms 1000}))
        "receive-limit must be between zero and ten")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume (fn [_ _ _])
                         :client client
                         :num-workers 1
                         :num-receivers 1
                         :message-channel-size 10
                         :receive-limit 10
                         :consume-limit 1025
                         :long-polling-duration 10
                         :exceptional-poll-delay-ms 1000}))
        "consuem-limit must be between 0 and 1024")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume (fn [_ _ _])
                         :client client
                         :num-workers 1
                         :num-receivers 1
                         :message-channel-size 10
                         :receive-limit 10
                         :consume-limit 0
                         :long-polling-duration 21
                         :exceptional-poll-delay-ms 1000}))
        "long-polling-duration must be between zero and twenty")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume (fn [_ _ _])
                         :client client
                         :num-workers 1
                         :num-receivers 1
                         :message-channel-size 10
                         :receive-limit 10
                         :consume-limit 0
                         :long-polling-duration 20
                         :exceptional-poll-delay-ms 0}))
        "exceptional-poll-delay-ms must be a positive value")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume (fn [_ _ _])
                         :client client
                         :num-workers 1
                         :num-receivers 1
                         :message-channel-size 10
                         :receive-limit 10
                         :consume-limit 0
                         :long-polling-duration 20
                         :exceptional-poll-delay-ms 0
                         :heartbeat 60
                         :visibility-timeout-in-heartbeat 61}))
        "heartbeat is set but heartbeat-timeout isn't set")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume (fn [_ _ _])
                         :client client
                         :num-workers 1
                         :num-receivers 1
                         :message-channel-size 10
                         :receive-limit 10
                         :consume-limit 0
                         :long-polling-duration 20
                         :exceptional-poll-delay-ms 1000
                         :heartbeat 60
                         :heartbeat-timeout 10
                         :visibility-timeout-in-heartbeat 61}))
        "heartbeat is bigger than heartbeat-timeout")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume (fn [_ _ _])
                         :client client
                         :num-workers 1
                         :num-receivers 1
                         :message-channel-size 10
                         :receive-limit 10
                         :consume-limit 0
                         :long-polling-duration 20
                         :exceptional-poll-delay-ms 1000
                         :heartbeat 60
                         :heartbeat-timeout 300}))
        "heartbeat is set but visibility-timeout-in-heartbeat isn't set")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume (fn [_ _ _])
                         :client client
                         :num-workers 1
                         :num-receivers 1
                         :message-channel-size 10
                         :receive-limit 10
                         :consume-limit 0
                         :long-polling-duration 20
                         :exceptional-poll-delay-ms 1000
                         :heartbeat 60
                         :heartbeat-timeout 300
                         :visibility-timeout-in-heartbeat 59}))
        "heartbeat is bigger than visibility-timeout-in-heartbeat")
    (is (thrown? AssertionError
          (new-consumer {:queue-url "https://ap..."
                         :consume (fn [_ _ _])
                         :client client
                         :num-workers 1
                         :num-receivers 1
                         :message-channel-size 10
                         :receive-limit 10
                         :consume-limit 0
                         :long-polling-duration 20
                         :exceptional-poll-delay-ms 1000
                         :stop-timeout-ms -1}))
        "stop-timeout-ms must not be negative")))

(deftest heartbeat-test
  (testing "Heartbeat stops when the consumer is stopped"
    (let [visibility-change-count (atom 0)
          stop-chan (a/promise-chan)
          client (reify p/ISqsClient
                   (receive-message [_ _] (a/go {:messages nil :error nil}))
                   (delete-message [_ _] (a/go {:error nil}))
                   (change-message-visibility [_ _]
                     (swap! visibility-change-count inc)
                     (a/go {:error nil}))
                   (get-message-id [_ message] (str message))
                   (get-recipient-handle [_ message] (str message))
                   (stop [_]))]
      (#'consumer/heartbeat* {:client client
                              :queue-url "https://ap..."
                              :heartbeat 1
                              :heartbeat-timeout 60
                              :visibility-timeout-in-heartbeat 2
                              :heartbeat-stop-chan stop-chan}
                             (promise)
                             "message")
      (a/<!! (a/timeout 1500))
      (let [called @visibility-change-count]
        (is (pos? called)
            "heartbeat extends the visibility timeout while the message is not handled")
        ;; `-stop` puts a value into the heartbeat-stop-chan
        (a/put! stop-chan true)
        (a/<!! (a/timeout 1500))
        (is (= called @visibility-change-count)
            "heartbeat does not call the stopped client")))))

(defn- fake-client
  "A client which returns `messages` at the first receive-message and nothing after that.
   Calls are recorded into the `calls` atom.
   change-message-visibility for the receipt handles in `slow-handles` takes 500 msecs."
  [calls messages & [slow-handles]]
  (let [first? (atom true)]
    (reify p/ISqsClient
      (receive-message [_ _]
        (swap! calls update :receive inc)
        (a/go
          (if (compare-and-set! first? true false)
            {:messages messages :error nil}
            (do (a/<! (a/timeout 100))
                {:messages [] :error nil}))))
      (delete-message [_ {:keys [receipt-handle]}]
        (swap! calls update :deleted conj receipt-handle)
        (a/go {:error nil}))
      (change-message-visibility [_ {:keys [receipt-handle visibility-timeout]}]
        (swap! calls update :visibility conj [receipt-handle visibility-timeout])
        (a/go
          (when (contains? slow-handles receipt-handle)
            (a/<! (a/timeout 500)))
          (swap! calls update :visibility-done conj receipt-handle)
          {:error nil}))
      (get-message-id [_ message] message)
      (get-recipient-handle [_ message] message)
      (stop [_]
        (swap! calls assoc :stopped? true)))))

(defn- start-fake-consumer
  [client consume & [opts]]
  (p/-start (new-consumer (merge {:queue-url "https://ap..."
                                  :consume consume
                                  :client client
                                  :num-workers 1
                                  :num-receivers 1
                                  :message-channel-size 20
                                  :receive-limit 10
                                  :consume-limit 0
                                  :long-polling-duration 20
                                  :exceptional-poll-delay-ms 1000
                                  :receiver-enabled (atom true)}
                                 opts))))

(def ^:private init-calls
  {:receive 0 :deleted [] :visibility [] :visibility-done #{} :stopped? false})

(deftest stop-test
  (testing "Receivers stop even if they are disabled when the consumer is stopped"
    (let [calls (atom init-calls)
          consumer (start-fake-consumer (fake-client calls []) (fn [_ respond _] (respond)))]
      (a/<!! (a/timeout 300))
      (p/-disable-receivers consumer)
      (a/<!! (a/timeout 300))
      (p/-stop consumer)
      (let [called (:receive @calls)]
        (is (pos? called))
        ;; If a receiver were still alive, it would start to receive again
        (p/-enable-receivers consumer)
        (a/<!! (a/timeout 1500))
        (is (= called (:receive @calls))
            "receivers do not call the client of the stopped consumer"))))

  (testing "Messages which a receiver could not put into the full buffer are released before -stop returns"
    (let [calls (atom init-calls)
          messages (mapv #(str "m" %) (range 10))
          consumed (atom [])
          gate (promise)
          consume (fn [message respond _]
                    (swap! consumed conj message)
                    ;; blocks the only worker
                    @gate
                    (respond))
          ;; m0 is being consumed, m1 and m2 are in the buffer and the receiver holds the rest
          consumer (start-fake-consumer (fake-client calls messages #{"m9"}) consume {:message-channel-size 2})]
      (a/<!! (a/timeout 300))
      (is (= ["m0"] @consumed))
      (p/-stop consumer)
      (is (= (set (map #(vector % 0) (rest messages)))
             (set (:visibility @calls))))
      (is (= (set (rest messages))
             (:visibility-done @calls))
          "-stop waits for the release of the messages held by the receiver, too")
      (deliver gate true)
      (a/<!! (a/timeout 500))
      (is (= ["m0"] @consumed))))

  (testing "A worker does not consume a message which is already taken by -stop"
    (let [calls (atom init-calls)
          consumed (atom [])
          consumer (start-fake-consumer (fake-client calls []) (fn [message respond _]
                                                                 (swap! consumed conj message)
                                                                 (respond)))]
      ;; This message is not registered as unconsumed, as if -stop had already taken it
      ;; just after a worker committed to take it from the message-chan.
      (a/>!! (:message-chan consumer) {:message "orphan" :promise (promise)})
      (a/<!! (a/timeout 300))
      (is (= [] @consumed))
      (p/-stop consumer)))

  (testing "A busy worker does not consume the rest of the buffer after the consumer is stopped"
    (let [calls (atom init-calls)
          messages (mapv #(str "m" %) (range 10))
          consumed (atom [])
          gate (promise)
          consume (fn [message respond _]
                    (swap! consumed conj message)
                    ;; blocks the only worker
                    @gate
                    (respond))
          consumer (start-fake-consumer (fake-client calls messages) consume)]
      (a/<!! (a/timeout 300))
      (is (= ["m0"] @consumed))
      (p/-stop consumer)
      (is (= (set (map #(vector % 0) (rest messages)))
             (set (:visibility @calls)))
          "the visibility timeout of the buffered messages is set to 0 before -stop returns")
      (is (true? (:stopped? @calls)))
      (deliver gate true)
      (a/<!! (a/timeout 500))
      (is (= ["m0"] @consumed)
          "buffered messages are not consumed")
      (is (= ["m0"] (:deleted @calls))
          "the message being consumed can still be responded"))))

(deftest respond-and-raise-concurrently-test
  (testing "Only one sign is taken even if respond and raise are called at the same time"
    (let [num-signs 10
          num-threads 8
          client (reify p/ISqsClient
                   (receive-message [_ _] (a/go {:messages nil :error nil}))
                   (delete-message [_ _] (a/go {:error nil}))
                   (change-message-visibility [_ _] (a/go {:error nil}))
                   (get-message-id [_ message] message)
                   (get-recipient-handle [_ message] message)
                   (stop [_]))
          remaining-signs (fn []
                            (let [consume-chan (a/chan num-signs)
                                  consumer {:client client
                                            :queue-url "https://ap..."
                                            :consume-chan consume-chan}
                                  p (promise)
                                  start (CountDownLatch. 1)
                                  threads (mapv (fn [i]
                                                  (a/thread
                                                    (.await start)
                                                    (a/<!! (if (even? i)
                                                             (#'consumer/respond* consumer p "message")
                                                             (#'consumer/raise* consumer p "message")))))
                                                (range num-threads))]
                              (dotimes [_ num-signs]
                                (a/>!! consume-chan :consuming))
                              (.countDown start)
                              (run! a/<!! threads)
                              (a/close! consume-chan)
                              (count (a/<!! (a/into [] consume-chan)))))]
      (is (= #{(dec num-signs)}
             (set (repeatedly 500 remaining-signs)))))))

(defn- failing-client
  "A client whose requests return the given results.
   It returns `messages` at the first receive-message and `receive` after that."
  [{:keys [messages receive delete visibility]}]
  (let [first? (atom true)]
    (reify p/ISqsClient
      (receive-message [_ _]
        (a/go
          (if (and messages (compare-and-set! first? true false))
            {:messages messages :error nil}
            (do (a/<! (a/timeout 100))
                (or receive {:messages [] :error nil})))))
      (delete-message [_ _]
        (a/go (or delete {:error nil})))
      (change-message-visibility [_ _]
        (a/go (or visibility {:error nil})))
      (get-message-id [_ message] message)
      (get-recipient-handle [_ message] message)
      (stop [_]))))

(def ^:private logger-ns 'gluttony.record.consumer)

(defn- wait-until
  "Waits until (pred) returns logical true, for a second at most. Returns whether it did."
  [pred]
  (loop [n 100]
    (cond
      (pred) true
      (zero? n) false
      :else (do (Thread/sleep 10)
                (recur (dec n))))))

(defn- warnings-and-errors
  "with-log collects logs of all levels, so picks the ones to be checked."
  []
  (filter #(contains? #{:warn :error} (:level %)) (the-log)))

(defn- recording-client
  "A client which records the start and the end of the requests into the `events` atom in order.
   `polls` is a coll of [msecs messages], which are the results of receive-message.
   No message is received after that.
   `request-msecs` is a map of how long the other requests take. The default is 100."
  [events polls & [request-msecs]]
  (let [polls (atom polls)
        request (fn [& event]
                  (swap! events conj (vec event))
                  (a/go
                    (a/<! (a/timeout (get request-msecs (first event) 100)))
                    (swap! events conj (conj (vec event) :done))
                    {:error nil}))]
    (reify p/ISqsClient
      (receive-message [_ _]
        (let [[[[msecs messages]] _] (swap-vals! polls rest)]
          (a/go
            (a/<! (a/timeout (or msecs 100)))
            {:messages messages :error nil})))
      (delete-message [_ {:keys [receipt-handle]}]
        (request :delete receipt-handle))
      (change-message-visibility [_ {:keys [receipt-handle visibility-timeout]}]
        (request :visibility receipt-handle visibility-timeout))
      (get-message-id [_ message] message)
      (get-recipient-handle [_ message] message)
      (stop [_]
        (swap! events conj [:stop])))))

(defn- happened?
  "Returns true if the event happened, before the client was stopped if it has been."
  [events event]
  (contains? (set (take-while #(not= [:stop] %) @events)) event))

(deftest stop-timeout-test
  (testing "-stop waits for the consume function in progress and its request, and releases the rest in the meantime"
    (with-log
      (let [events (atom [])
            consumed (atom [])
            gate (promise)
            consumer (start-fake-consumer (recording-client events [[0 ["m0" "m1" "m2"]]])
                                          (fn [message respond _]
                                            (swap! consumed conj message)
                                            @gate
                                            (respond))
                                          {:stop-timeout-ms 5000})
            _ (is (true? (wait-until #(seq @consumed))))
            stopped (future (p/-stop consumer))]
        (is (true? (wait-until #(and (happened? events [:visibility "m1" 0 :done])
                                     (happened? events [:visibility "m2" 0 :done]))))
            "buffered messages are released without waiting for the message in progress")
        (is (= :waiting (deref stopped 300 :waiting)))
        (deliver gate true)
        (is (not= :waiting (deref stopped 2000 :waiting)))
        (is (= ["m0"] @consumed))
        (is (happened? events [:delete "m0" :done]))
        (is (= [:stop] (last @events)))
        (is (= [] (warnings-and-errors))))))

  (testing "-stop waits for respond which is called after the consume function returns"
    (let [events (atom [])
          respond-fn (promise)
          consumer (start-fake-consumer (recording-client events [[0 ["m0"]]])
                                        (fn [_ respond _] (deliver respond-fn respond))
                                        {:stop-timeout-ms 5000 :consume-limit 1})
          respond (deref respond-fn 1000 nil)
          stopped (future (p/-stop consumer))]
      (is (= :waiting (deref stopped 500 :waiting)))
      (is (= {:error nil} (a/<!! (respond)))
          "respond returns the result of the request")
      (is (not= :waiting (deref stopped 2000 :waiting)))
      (is (happened? events [:delete "m0" :done]))))

  (testing "-stop waits for the request of whichever of respond and raise is called first"
    (let [events (atom [])
          started (promise)
          consumer (start-fake-consumer (recording-client events [[0 ["m0"]]] {:delete 500 :visibility 10})
                                        (fn [_ respond _]
                                          (respond)
                                          (deliver started true)
                                          ;; raise is called, whose request is completed before that of respond
                                          (throw (ex-info "something wrong" {})))
                                        {:stop-timeout-ms 5000})]
      (is (true? (deref started 1000 nil)))
      (p/-stop consumer)
      (is (happened? events [:visibility "m0" 0 :done]))
      (is (happened? events [:delete "m0" :done]))))

  (testing "-stop waits for the consume function to return even if respond is already called"
    (let [events (atom [])
          responded (promise)
          returned? (atom false)
          consumer (start-fake-consumer (recording-client events [[0 ["m0"]]] {:delete 10})
                                        (fn [_ respond _]
                                          (a/<!! (respond))
                                          (deliver responded true)
                                          (Thread/sleep 500)
                                          (reset! returned? true))
                                        {:stop-timeout-ms 5000})]
      (is (true? (deref responded 1000 nil)))
      (p/-stop consumer)
      (is (true? @returned?))))

  (testing "Heartbeats of a message in progress continue while -stop waits, and stop after that"
    (let [events (atom [])
          started (promise)
          num-heartbeats (fn [] (count (filter #{[:visibility "m0" 2]} @events)))
          consumer (start-fake-consumer (recording-client events [[0 ["m0"]]])
                                        ;; never calls respond or raise
                                        (fn [_ _ _] (deliver started true))
                                        {:stop-timeout-ms 2500
                                         :heartbeat 1
                                         :heartbeat-timeout 60
                                         :visibility-timeout-in-heartbeat 2})]
      (is (true? (deref started 1000 nil)))
      (is (zero? (num-heartbeats)))
      (p/-stop consumer)
      (let [n (num-heartbeats)]
        (is (<= 2 n))
        (a/<!! (a/timeout 1300))
        (is (= n (num-heartbeats))))))

  (testing "-stop waits for the long polling in progress and the release of messages received by it"
    (let [events (atom [])
          consumed (atom [])
          consumer (start-fake-consumer (recording-client events [[600 ["m0" "m1"]]])
                                        (fn [message respond _]
                                          (swap! consumed conj message)
                                          (respond))
                                        {:stop-timeout-ms 5000})]
      (a/<!! (a/timeout 100))
      (p/-stop consumer)
      (is (happened? events [:visibility "m0" 0 :done]))
      (is (happened? events [:visibility "m1" 0 :done]))
      (is (= [:stop] (last @events)))
      (is (= [] @consumed))))

  (testing "-stop gives up waiting after stop-timeout-ms with a warning"
    (with-log
      (let [events (atom [])
            started (promise)
            gate (promise)
            consumer (start-fake-consumer (recording-client events [[0 ["m0"]] [3000 []]])
                                          (fn [_ respond _]
                                            (deliver started true)
                                            @gate
                                            (respond))
                                          {:stop-timeout-ms 500})
            _ (deref started 1000 nil)
            start (System/currentTimeMillis)]
        (p/-stop consumer)
        (is (<= 450 (- (System/currentTimeMillis) start) 1500))
        (is (= [[:stop]] @events))
        (is (logged? logger-ns :warn
                     #"500 msecs passed. in progress:\(.*\"m0\""))
        (deliver gate true))))

  (testing "-stop does not wait when stop-timeout-ms is 0"
    (with-log
      (let [events (atom [])
            started (promise)
            gate (promise)
            consumer (start-fake-consumer (recording-client events [[0 ["m0"]] [3000 []]])
                                          (fn [_ respond _]
                                            (deliver started true)
                                            @gate
                                            (respond))
                                          {:stop-timeout-ms 0})
            _ (deref started 1000 nil)
            start (System/currentTimeMillis)]
        (is (= {} @(:in-progress consumer))
            "messages in progress are not kept")
        (p/-stop consumer)
        (is (< (- (System/currentTimeMillis) start) 400))
        (is (= [[:stop]] @events))
        (is (= [] (warnings-and-errors)))
        (deliver gate true))))

  (testing "Messages which are done are not kept"
    (let [events (atom [])
          messages (mapv #(str "m" %) (range 10))
          consumer (start-fake-consumer (recording-client events [[0 messages]] {:delete 10 :visibility 10})
                                        (fn [message respond raise]
                                          (if (= "m0" message) (raise) (respond)))
                                        {:stop-timeout-ms 5000})]
      (is (true? (wait-until #(= 10 (count (filter (comp #{:done} peek) @events))))))
      (is (true? (wait-until #(= [[:receiver 0]] (keys @(:in-progress consumer))))))
      (p/-stop consumer))))

(deftest blocking-consume-test
  (testing "The consume function can perform blocking operations"
    (let [calls (atom init-calls)
          raised (atom [])
          consumer (start-fake-consumer
                    (fake-client calls ["m0"])
                    (fn [message respond raise]
                      (try
                        (a/<!! (a/timeout 10))
                        (respond)
                        (catch Throwable e
                          (swap! raised conj [message e])
                          (raise)))))]
      (is (true? (wait-until #(seq (:deleted @calls)))))
      (is (= ["m0"] (:deleted @calls)))
      (is (= [] @raised))
      (p/-stop consumer)))

  (testing "The consume function does not occupy a thread for go blocks while it blocks"
    ;; With the default executors of core.async, go blocks run on a thread pool which grows on demand,
    ;; so that a blocking consume function does not stall other go blocks even if it runs in a go block.
    ;; Here go blocks run on a single thread, as users can configure with clojure.core.async.executor-factory.
    (let [^ExecutorService go-executor (Executors/newSingleThreadExecutor)
          executor-for dispatch/executor-for]
      (try
        (with-redefs [dispatch/executor-for (fn [workload]
                                              (if (= :core-async-dispatch workload)
                                                go-executor
                                                (executor-for workload)))]
          (let [calls (atom init-calls)
                started (promise)
                gate (CountDownLatch. 1)
                consumer (start-fake-consumer
                          (fake-client calls ["m0"])
                          (fn [_ respond _]
                            (deliver started true)
                            (.await gate)
                            (respond)))]
            (is (true? (deref started 1000 :timeout)))
            (is (= :done (first (a/alts!! [(a/go :done) (a/timeout 1000)])))
                "another go block runs while the consume function blocks")
            (.countDown gate)
            (is (true? (wait-until #(seq (:deleted @calls)))))
            (p/-stop consumer)))
        (finally
          (.shutdown go-executor)))))

  (testing "A worker does not take the next message until the consume function returns"
    (let [calls (atom init-calls)
          started (atom [])
          gate (CountDownLatch. 1)
          consumer (start-fake-consumer
                    (fake-client calls ["m0" "m1" "m2" "m3"])
                    (fn [message respond _]
                      (swap! started conj message)
                      (.await gate)
                      (respond))
                    {:num-workers 2})]
      (is (true? (wait-until #(= 2 (count @started)))))
      ;; gives the workers time to take more messages if they could
      (a/<!! (a/timeout 200))
      (is (= 2 (count @started)))
      (.countDown gate)
      (is (true? (wait-until #(= 4 (count (:deleted @calls))))))
      (p/-stop consumer)))

  (testing "An exception thrown by the consume function is caught and the message is raised"
    (with-log
      (let [calls (atom init-calls)
            consumer (start-fake-consumer
                      (fake-client calls ["m0"])
                      (fn [_ _ _]
                        (throw (ex-info "failed to consume" {}))))]
        (is (true? (wait-until #(seq (:visibility @calls)))))
        (is (= [] (:deleted @calls)))
        (is (logged? logger-ns :error [Exception "failed to consume"]
                     #"The consume function threw an exception for message-id:m0"))
        (p/-stop consumer)))))

(deftest error-log-test
  (testing "An error of receive-message is logged"
    (with-log
      ;; an anomaly map like the one which aws-api returns
      (let [consumer (start-fake-consumer (failing-client {:receive {:messages nil
                                                                     :error {:category :cognitect.anomalies/fault}}})
                                          (fn [_ respond _] (respond)))]
        (a/<!! (a/timeout 300))
        (p/-stop consumer)
        (is (logged? logger-ns :warn #"receiver 0 could not receive messages.*:cognitect.anomalies/fault"))
        (is (= 1 (count (warnings-and-errors)))
            "The receiver waits for exceptional-poll-delay-ms, so the error is logged only once"))))

  (testing "A channel of receive-message closed without a result is handled as an error"
    (with-log
      (let [receive-count (atom 0)
            client (reify p/ISqsClient
                     (receive-message [_ _]
                       (swap! receive-count inc)
                       (doto (a/chan) (a/close!)))
                     (delete-message [_ _] (a/go {:error nil}))
                     (change-message-visibility [_ _] (a/go {:error nil}))
                     (get-message-id [_ message] message)
                     (get-recipient-handle [_ message] message)
                     (stop [_]))
            consumer (start-fake-consumer client (fn [_ respond _] (respond)))]
        (a/<!! (a/timeout 300))
        (p/-stop consumer)
        (is (= 1 @receive-count)
            "The receiver waits for exceptional-poll-delay-ms")
        (is (logged? logger-ns :warn #"receiver 0 could not receive messages.*:no-result")))))

  (testing "An error of receive-message caused by stopping the consumer is not logged"
    (with-log
      (let [started (promise)
            gate (a/chan)
            client (reify p/ISqsClient
                     (receive-message [_ _]
                       (deliver started true)
                       (a/go
                         ;; returns an error when the gate is closed
                         (a/<! gate)
                         {:messages nil :error (ex-info "closed" {})}))
                     (delete-message [_ _] (a/go {:error nil}))
                     (change-message-visibility [_ _] (a/go {:error nil}))
                     (get-message-id [_ message] message)
                     (get-recipient-handle [_ message] message)
                     (stop [_]))
            consumer (start-fake-consumer client (fn [_ respond _] (respond)))]
        (is (true? (deref started 1000 :timeout)))
        ;; stops the consumer while receive-message is running
        (p/-stop consumer)
        (a/close! gate)
        (is (wait-until #(logged? logger-ns :debug #"receiver 0 receives"))
            "The receiver has processed the error")
        (is (= [] (warnings-and-errors))))))

  (testing "An error of delete-message by respond is logged"
    (with-log
      (let [res (promise)
            error (ex-info "failed to delete" {})
            consumer (start-fake-consumer (failing-client {:messages ["m0"]
                                                           :delete {:error error}})
                                          (fn [_ respond _]
                                            (deliver res (a/<!! (respond)))))]
        (is (= {:error error} (deref res 1000 :timeout))
            "respond still returns the result to the caller")
        (p/-stop consumer)
        (is (logged? logger-ns :warn [Exception "failed to delete"] #"message-id:m0 could not be deleted")))))

  (testing "An error of change-message-visibility by raise is logged"
    (with-log
      (let [res (promise)
            error (ex-info "failed to change" {})
            consumer (start-fake-consumer (failing-client {:messages ["m0"]
                                                           :visibility {:error error}})
                                          (fn [_ _ raise]
                                            (deliver res (a/<!! (raise 30)))))]
        (is (= {:error error} (deref res 1000 :timeout))
            "raise still returns the result to the caller")
        (p/-stop consumer)
        (is (logged? logger-ns :warn [Exception "failed to change"]
                     #"message-id:m0 could not change its visibility timeout to 30")))))

  (testing "An exception thrown by the consume function is logged, and the message is raised"
    (with-log
      (let [calls (atom init-calls)
            consumer (start-fake-consumer (fake-client calls ["m0"])
                                          (fn [_ _ _]
                                            (throw (ex-info "something wrong" {}))))]
        (a/<!! (a/timeout 300))
        (p/-stop consumer)
        (is (= [["m0" 0]] (:visibility @calls)))
        (is (logged? logger-ns :error [Exception "something wrong"]
                     #"consume function threw an exception for message-id:m0")))))

  (testing "An error of heartbeat for a message which is handled in the meantime is not logged"
    (with-log
      (let [stop-chan (a/promise-chan)
            p (promise)
            started (promise)
            gate (a/chan)
            done (promise)
            client (reify p/ISqsClient
                     (receive-message [_ _] (a/go {:messages [] :error nil}))
                     (delete-message [_ _] (a/go {:error nil}))
                     (change-message-visibility [_ _]
                       (deliver started true)
                       (let [res (a/chan 1)]
                         (a/go
                           ;; returns an error when the gate is closed
                           (a/<! gate)
                           (a/>! res {:error (ex-info "already deleted" {})})
                           (a/close! res)
                           (deliver done true))
                         res))
                     (get-message-id [_ message] message)
                     (get-recipient-handle [_ message] message)
                     (stop [_]))]
        (#'consumer/heartbeat* {:client client
                                :queue-url "https://ap..."
                                :heartbeat 1
                                :heartbeat-timeout 60
                                :visibility-timeout-in-heartbeat 2
                                :heartbeat-stop-chan stop-chan}
                               p
                               "m0")
        (is (true? (deref started 2000 :timeout)))
        ;; The message is responded while the request of heartbeat is running.
        (deliver p :respond)
        (a/close! gate)
        (is (true? (deref done 1000 :timeout)))
        ;; gives the heartbeat time to take the result
        (a/<!! (a/timeout 200))
        (a/put! stop-chan true)
        (is (= [] (warnings-and-errors))))))

  (testing "An error of change-message-visibility by heartbeat is logged"
    (with-log
      (let [stop-chan (a/promise-chan)
            p (promise)]
        (#'consumer/heartbeat* {:client (failing-client {:visibility {:error (ex-info "failed to extend" {})}})
                                :queue-url "https://ap..."
                                :heartbeat 1
                                :heartbeat-timeout 60
                                :visibility-timeout-in-heartbeat 2
                                :heartbeat-stop-chan stop-chan}
                               p
                               "m0")
        (a/<!! (a/timeout 1300))
        (a/put! stop-chan true)
        (is (logged? logger-ns :warn [Exception "failed to extend"]
                     #"message-id:m0 could not extend the visibility timeout by heartbeat"))))))
