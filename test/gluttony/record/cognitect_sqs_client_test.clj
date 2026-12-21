(ns gluttony.record.cognitect-sqs-client-test
  (:require
   [clojure.core.async :as a]
   [clojure.test :refer [deftest is testing]]
   [cognitect.aws.client.api :as aws]
   [gluttony.protocols :as p]
   [gluttony.record.cognitect-sqs-client :as cognitect-client]))

(def ^:private request
  {:queue-url "https://ap..."
   :max-number-of-messages 10
   :wait-time-seconds 0})

(defn- take-or-timeout
  [ch msecs]
  (let [[v port] (a/alts!! [ch (a/timeout msecs)])]
    (if (= ch port)
      v
      :test-timeout)))

(defn- received
  [& receipt-handles]
  {:Messages (mapv #(hash-map :MessageId (str "id-" %) :ReceiptHandle %) receipt-handles)})

(deftest receive-message-timeout-test
  (let [client (cognitect-client/->CognitectSQSClient :aws-client true)]
    (testing "A result is returned as it is if it comes in time"
      (with-redefs [cognitect-client/receive-timeout-margin-msecs 100
                    aws/invoke-async (fn [_ _]
                                       (a/go
                                         ;; longer than the margin, shorter than wait-time-seconds + the margin
                                         (a/<! (a/timeout 400))
                                         (received "h0")))]
        (is (= {:messages [{:message-id "id-h0" :receipt-handle "h0"}] :error nil}
               (take-or-timeout (p/receive-message client (assoc request :wait-time-seconds 1)) 2000)))))

    (testing "An error is returned if a request never returns"
      (with-redefs [cognitect-client/receive-timeout-margin-msecs 100
                    aws/invoke-async (fn [_ _] (a/chan))]
        (is (= {:messages nil :error {:type :receive-timeout :timeout-msecs 100}}
               (take-or-timeout (p/receive-message client request) 2000)))))

    (testing "Messages which are received after the timeout are released"
      (let [ops (atom [])]
        (with-redefs [cognitect-client/receive-timeout-margin-msecs 100
                      aws/invoke-async (fn [_ {:keys [op] :as op-map}]
                                         (swap! ops conj op-map)
                                         (a/go
                                           (if (= :ReceiveMessage op)
                                             (do (a/<! (a/timeout 400))
                                                 (received "h0" "h1"))
                                             {})))]
          (is (= {:messages nil :error {:type :receive-timeout :timeout-msecs 100}}
                 (take-or-timeout (p/receive-message client request) 2000)))
          (a/<!! (a/timeout 600))
          (is (= #{{:QueueUrl "https://ap..." :ReceiptHandle "h0" :VisibilityTimeout 0}
                   {:QueueUrl "https://ap..." :ReceiptHandle "h1" :VisibilityTimeout 0}}
                 (->> @ops
                      (filter #(= :ChangeMessageVisibility (:op %)))
                      (map :request)
                      (set)))))))

    (testing "A release which never returns does not block the releases of the other late messages"
      (let [ops (atom [])]
        (with-redefs [cognitect-client/receive-timeout-margin-msecs 100
                      aws/invoke-async (fn [_ {:keys [op request] :as op-map}]
                                         (swap! ops conj op-map)
                                         (cond
                                           (= :ReceiveMessage op)
                                           (a/go
                                             (a/<! (a/timeout 400))
                                             (received "h0" "h1" "h2"))

                                           ;; The release of h0 never returns.
                                           (= "h0" (:ReceiptHandle request))
                                           (a/chan)

                                           :else
                                           (a/go {})))]
          (take-or-timeout (p/receive-message client request) 2000)
          (a/<!! (a/timeout 600))
          (is (= #{"h0" "h1" "h2"}
                 (->> @ops
                      (filter #(= :ChangeMessageVisibility (:op %)))
                      (map (comp :ReceiptHandle :request))
                      (set)))))))

    (testing "An error is returned if the channel of aws-api is closed without a result"
      (with-redefs [aws/invoke-async (fn [_ _]
                                       (doto (a/chan) (a/close!)))]
        (is (= {:messages nil :error {:type :no-result}}
               (take-or-timeout (p/receive-message client request) 2000)))))))
