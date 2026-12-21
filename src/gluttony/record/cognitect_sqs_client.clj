(ns gluttony.record.cognitect-sqs-client
  (:require
   [camel-snake-kebab.core :as csk]
   [camel-snake-kebab.extras :as cske]
   [clojure.core.async :as a]
   [clojure.tools.logging :as log]
   [cognitect.aws.client.api :as aws]
   [cognitect.aws.client.protocol :as cognitect.protocol]
   [gluttony.protocols :as p]))

(defn- invoke-async
  [client op-map]
  (let [op-map (update op-map :request #(cske/transform-keys csk/->PascalCaseKeyword %))]
    (a/go
      (when-let [res (a/<! (aws/invoke-async client op-map))]
        (cske/transform-keys csk/->kebab-case-keyword res)))))

(def ^:private receive-timeout-margin-msecs
  "How long receive-message waits for the result in addition to wait-time-seconds.
   The default HTTP client of aws-api has no timeout for a request,
   so the result may never come, for example when the connection is lost silently."
  30000)

(defn- release-late-messages
  "Makes messages which are received after the timeout visible again immediately,
   because the caller of receive-message has already given up the request."
  [sqs-client queue-url res-chan]
  (a/go
    ;; waits for the result of the request which the caller has given up
    (let [messages (:messages (a/<! res-chan))]
      (doseq [{:keys [message-id receipt-handle]} messages]
        ;; Each message is released independently,
        ;; so that a request which never returns does not block the others.
        (a/go
          (let [{:keys [error]} (a/<! (p/change-message-visibility sqs-client {:queue-url queue-url
                                                                               :receipt-handle receipt-handle
                                                                               :visibility-timeout 0}))]
            (when error
              (log/warnf "message-id:%s was received after the timeout and could not be released. It stays invisible until its visibility timeout. error:%s"
                         message-id (pr-str error)))))))))

(defrecord CognitectSQSClient
  ;; AWS SQS client implementation using cognitect.aws.client.api
  ;; The structure of Output of functions are same as `(:response (:ReceiveMessage (aws/ops client)))`,
  ;; but the keys are kebab-case-keyword.
  [client given-client?]
  p/ISqsClient
  (receive-message [this {:keys [queue-url wait-time-seconds] :as request}]
    (a/go
      (let [request (merge {:message-attribute-names ["All"]
                            :message-system-attribute-names ["All"]}
                           request)
            timeout-msecs (+ (* (or wait-time-seconds 0) 1000) receive-timeout-margin-msecs)
            res-chan (invoke-async client {:op :ReceiveMessage :request request})
            [response port] (a/alts! [res-chan (a/timeout timeout-msecs)])]
        (cond
          (not= res-chan port)
          (do
            ;; The request is not cancelled and may still succeed.
            (release-late-messages this queue-url res-chan)
            {:messages nil :error {:type :receive-timeout :timeout-msecs timeout-msecs}})

          ;; The channel is closed without a result.
          (nil? response)
          {:messages nil :error {:type :no-result}}

          (contains? response :category)
          {:messages nil :error response}

          :else
          {:messages (:messages response) :error nil}))))
  (delete-message [_ request]
    (a/go
      (let [response (a/<! (invoke-async client {:op :DeleteMessage :request request}))]
        {:error (when (contains? response :category)
                  response)})))
  (change-message-visibility [_ request]
    (a/go
      (let [response (a/<! (invoke-async client {:op :ChangeMessageVisibility :request request}))]
        {:error (when (contains? response :category)
                  response)})))
  (get-message-id [_ message]
    (:message-id message))
  (get-recipient-handle [_ message]
    (:receipt-handle message))
  (stop [_]
    (when-not given-client?
      (aws/stop client))))

(defn make-client
  "Makes a client of AWS SQS using aws-api.

   api-client - a client of aws-api for SQS, which is created by (cognitect.aws.client.api/client {:api :sqs}).
                Gluttony doesn't stop it, so stop it by yourself.
                If it is not given, a client is created and stopped when the consumer is stopped."
  ([]
   (make-client nil))
  ([api-client]
   {:pre [(or (satisfies? cognitect.protocol/Client api-client)
              (nil? api-client))]}
   (->CognitectSQSClient (or api-client
                             (aws/client {:api :sqs}))
                         (some? api-client))))
