(ns gluttony.core
  (:require
   [gluttony.protocols :as p]
   [gluttony.record.consumer :as c])
  (:import
   (gluttony.record.consumer
    Consumer)))

(defn start-consumer
  "Creates a consumer and runs it.

   The consumer runs two types of processes based on core.async/go-loop.

   1. Receiver
   A receiver receives messages from AWS SQS and pushes them into a local buffer, a core.async channel,
   as quickly as possible up to the configured buffer size.

   2. Worker
   A worker takes a message which the receivers push and invokes the consume function which you pass
   as the argument. It doesn't take the next message until the consume function returns.

   You MUST call stop-consumer when you no longer want to process messages.

   Input:
    queue-url - the url of an AWS SQS queue.
    consume - a function that takes three arguments:
              1. a message, which is what the client received.
                 software.amazon.awssdk.services.sqs.model.Message with gluttony.record.aws-sqs-client,
                 and a map whose keys are kebab-case keywords (e.g. :body, :message-id) with
                 gluttony.record.cognitect-sqs-client.
              2. respond, a function which MUST be invoked when the consume succeeds. It takes no arguments
                 and deletes the message.
              3. raise, a function which MUST be invoked when the consume fails. It takes zero or one
                 argument, which decides how long to delay in seconds for retrying. 0 to 43200 (12 hours).
                 When you pass no delay time, the message is retried as soon as possible.
              like this:
              (defn consume [message respond raise]
                (let [success? (...your computation uses the message...)]
                  (if success?
                    (respond)
                    (raise 10))))
              The consume function is called in a thread of clojure.core.async/thread, not in a go block,
              so it may perform blocking operations.
              If it throws an exception, the exception is logged and raise is invoked.
    client - An instance of gluttony.protocols/ISqsClient.
             See gluttony.record.aws-sqs-client/make-client and gluttony.record.cognitect-sqs-client/make-client.

   Optional arguments:
    :num-workers                     - the number of workers, which is the limit of the number of consume
                                       functions running at the same time.
                                       default: (Runtime/availableProcessors) - 1, at least 1
                                       Set a bigger number when the consume function mostly waits for I/O.
    :num-receivers                   - the number of receivers polling from sqs.
                                       default: (num-workers / 10) rounded down, at least 1,
                                                because each receiver is able to receive
                                                up to 10 messages at a time.
    :message-channel-size            - the number of messages to prefetch from sqs.
                                       default: 20 * num-receivers
    :receive-limit                   - the number of messages to receive at a time. 1 to 10.
                                       default: 10
    :consume-limit                   - the number of processing messages at the same time. 0 to 1024
                                       A message is being processed until respond or raise is invoked for it.
                                       If the consume function returns before the process is done,
                                       for instance by running it inside a go block,
                                       you may want to use this option.
                                       default: 0, which means gluttony doesn't care about how many messages
                                       are processed simultaneously.
    :long-polling-duration           - the duration (in seconds) for which the call waits for a message to
                                       arrive in the queue before returning. 0 to 20.
                                       default: 20
    :exceptional-poll-delay-ms       - when an error occurs while polling, a receiver waits for the
                                       number of ms until polling again.
                                       default: 10000 (10 seconds).
    :stop-timeout-ms                 - how long (in milliseconds) stop-consumer waits for the messages being
                                       processed and the long polling in progress. See stop-consumer.
                                       It should be longer than :long-polling-duration.
                                       default: 0, which means stop-consumer doesn't wait for them.
    :heartbeat                       - the interval (in seconds) at which the consumer extends the visibility
                                       timeout of a message, from when it is received until respond or raise
                                       is invoked for it. 1 to 43199.
                                       default: nil
                                       If it isn't set, heartbeat doesn't work.
                                       If it's set, :heartbeat-timeout is required.
                                       Refer to AWS documents for more detail: https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/working-with-messages.html
    :heartbeat-timeout               - the timeout (in seconds) of heartbeat, counted from when the message is
                                       received, including the time for which it waits in the local buffer.
                                       If your consume function doesn't call respond or raise within heartbeat
                                       timeout, the consumer doesn't extend message visibility any more.
                                       2 to 43200.
                                       default: nil
                                       :heartbeat-timeout must be longer than :heartbeat.
    :visibility-timeout-in-heartbeat - control visibility timeout (in seconds) in heartbeat.
                                       default: :heartbeat + 1
                                       :visibility-timeout-in-heartbeat must be longer than :heartbeat.
   Output:
    an instance of gluttony.record.consumer.Consumer"
  ^Consumer [queue-url consume client & [opts]]
  (let [num-workers (or (:num-workers opts)
                        (max 1 (dec (.availableProcessors (Runtime/getRuntime)))))
        num-receivers (or (:num-receivers opts)
                          (max 1 (int (/ num-workers 10))))
        message-channel-size (or (:message-channel-size opts)
                                 (* 20 num-receivers))
        receive-limit (or (:receive-limit opts)
                          10)
        consume-limit (or (:consume-limit opts)
                          0)
        long-polling-duration (or (:long-polling-duration opts)
                                  20)
        exceptional-poll-delay-ms (or (:exceptional-poll-delay-ms opts)
                                      10000)
        stop-timeout-ms (or (:stop-timeout-ms opts)
                            0)
        visibility-timeout-in-heartbeat (or (:visibility-timeout-in-heartbeat opts)
                                            (when (:heartbeat opts)
                                              (inc (:heartbeat opts))))
        consumer (c/new-consumer {:queue-url queue-url
                                  :consume consume
                                  :client client
                                  :num-workers num-workers
                                  :num-receivers num-receivers
                                  :message-channel-size message-channel-size
                                  :receive-limit receive-limit
                                  :consume-limit consume-limit
                                  :long-polling-duration long-polling-duration
                                  :exceptional-poll-delay-ms exceptional-poll-delay-ms
                                  :stop-timeout-ms stop-timeout-ms
                                  :heartbeat (:heartbeat opts)
                                  :heartbeat-timeout (:heartbeat-timeout opts)
                                  :visibility-timeout-in-heartbeat visibility-timeout-in-heartbeat
                                  :receiver-enabled (atom true)})]
    (p/-start consumer)))

(defn stop-consumer
  "Takes a consumer created by start-consumer and stops all processes and the client if it is not
   given by you. This should be called to stop consuming messages.

   Messages which are already received but not passed to the consume function yet are not consumed.
   Their visibility timeout is set to 0 so that they can be received again immediately.
   This function blocks until those requests are completed, 10 seconds at most.
   Because of that, it MUST NOT be called inside a go block.

   If :stop-timeout-ms of start-consumer is positive, this also waits for the following before stopping
   the client, :stop-timeout-ms at most. The two waits run at the same time,
   so this function blocks for the longer of 10 seconds and :stop-timeout-ms at most.
   - Messages being processed: the consume function returns, respond or raise is called and its request is
     completed. Their heartbeats continue in the meantime.
   - The long polling in progress, which is not canceled. Messages received by it are returned to the queue.
   When the time is up, message ids being processed are logged as a warning. Their threads are not interrupted.
   In this case this function MUST NOT be called inside the consume function, because it would wait for itself.

   If :stop-timeout-ms is 0 (default), it doesn't wait for them. Messages which a long polling receives after
   the client is stopped stay invisible until their visibility timeout."
  [^Consumer consumer]
  (p/-stop consumer))

(defn stop-receivers
  "Stops fetching messages from AWS SQS. start-receivers makes the receivers fetch again.
  WARN: The long polling in progress is not canceled, so messages may still be received
  for :long-polling-duration seconds after this is called."
  [^Consumer consumer]
  (p/-disable-receivers consumer))

(defn start-receivers
  "Starts fetching messages from AWS SQS again after stop-receivers."
  [^Consumer consumer]
  (p/-enable-receivers consumer))
