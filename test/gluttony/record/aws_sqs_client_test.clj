(ns gluttony.record.aws-sqs-client-test
  (:require
   [clojure.core.async :as a]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [gluttony.protocols :as p]
   [gluttony.test-helper :as th])
  (:import
   (software.amazon.awssdk.services.sqs.model
    SqsException)))

(use-fixtures :once th/test-client-fixture)

(defn- take-or-timeout
  [ch]
  (let [[v port] (a/alts!! [ch (a/timeout 10000)])]
    (if (= ch port)
      v
      :test-timeout)))

(deftest error-test
  (let [queue-url (str/replace (th/get-queue-url) (:queue-name th/config) "no-such-queue")]
    (testing "receive-message returns the exception of the SDK, not the CompletionException wrapping it"
      (let [res (take-or-timeout (p/receive-message th/aws-client {:queue-url queue-url
                                                                   :max-number-of-messages 1
                                                                   :wait-time-seconds 0}))]
        (is (= #{:messages :error} (set (keys res))))
        (is (nil? (:messages res)))
        (is (instance? SqsException (:error res)))))

    (testing "delete-message returns the exception of the SDK"
      (let [res (take-or-timeout (p/delete-message th/aws-client {:queue-url queue-url
                                                                  :receipt-handle "handle"}))]
        (is (instance? SqsException (:error res)))))

    (testing "change-message-visibility returns the exception of the SDK"
      (let [res (take-or-timeout (p/change-message-visibility th/aws-client {:queue-url queue-url
                                                                             :receipt-handle "handle"
                                                                             :visibility-timeout 0}))]
        (is (instance? SqsException (:error res)))))))
