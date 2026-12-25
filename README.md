# Gluttony
A consumer library using [core.async](https://github.com/clojure/core.async)
based on AWS SQS.

You can use this library with Standard queue but it is almost designed for FIFO queue.

[![Build and Test](https://github.com/toyokumo/gluttony/actions/workflows/build-and-test.yml/badge.svg)](https://github.com/toyokumo/gluttony/actions/workflows/build-and-test.yml)
[![cljdoc badge](https://cljdoc.org/badge/toyokumo/gluttony)](https://cljdoc.org/d/toyokumo/gluttony/CURRENT)
[![Clojars Project](https://img.shields.io/clojars/v/toyokumo/gluttony.svg)](https://clojars.org/toyokumo/gluttony)

## Installation
Add gluttony to your dependencies:

[![Clojars Project](https://clojars.org/toyokumo/gluttony/latest-version.svg)](https://clojars.org/toyokumo/gluttony)

Gluttony doesn't depend on a specific AWS client library, so add the dependencies of the SQS client you use as well.

| SQS client | Namespace | Dependencies to add |
|---|---|---|
| [AWS SDK for Java 2.x](https://github.com/aws/aws-sdk-java-v2) (recommended) | `gluttony.record.aws-sqs-client` | `software.amazon.awssdk/sqs` |
| [aws-api](https://github.com/cognitect-labs/aws-api) (legacy) | `gluttony.record.cognitect-sqs-client` | `com.cognitect.aws/api`, `com.cognitect.aws/endpoints`, `com.cognitect.aws/sqs` and `camel-snake-kebab/camel-snake-kebab` |

## Usage
```clojure
(require '[gluttony.core :as gluttony]
         '[gluttony.record.aws-sqs-client :as g.client])

(defn consume
  [message respond raise]
  ;; message is what the client received. With aws-sqs-client, it is an instance of
  ;; software.amazon.awssdk.services.sqs.model.Message, so its body is (.body message).
  ;; With cognitect-sqs-client, it is a map like {:body "..." :message-id "..."},
  ;; so its body is (:body message).
  (if (process (.body message))
    (respond)    ; deletes the message
    (raise 10))) ; makes the message received again 10 seconds later

(def consumer
  (gluttony/start-consumer "https://sqs.../my-queue.fifo" consume (g.client/make-client)
                           {:stop-timeout-ms 25000}))

;; when your application stops
(gluttony/stop-consumer consumer) ; waits for messages being processed. See "Stopping a consumer"
```

`make-client` takes an instance of `SqsAsyncClient` if you want to configure the client by yourself.
Gluttony doesn't close the client you give.

### The consume function
The consume function takes a message and two functions, `respond` and `raise`.

* Call `respond` when the message is processed successfully. It deletes the message from the queue.
* Call `raise` when it fails. It makes the message visible again so that it is received again.
  It takes the delay in seconds until then (0 to 43200), which is 0 by default.
* Call one of them once for every message.
  If neither is called, the message is received again after its visibility timeout,
  and it keeps occupying a place of `:consume-limit` when the option is set.
* If the consume function throws an exception, gluttony logs it and calls `raise`.
* The consume function may block, for example to call a database or an HTTP API synchronously.
  Gluttony calls it in a thread of `clojure.core.async/thread`, not in a `go` block.
* A message may be delivered more than once, as usual with SQS.
  For example, it is received again if deleting it fails. Make the consume function idempotent.

### Options
`start-consumer` takes a map of options as the fourth argument.

```clojure
(gluttony/start-consumer queue-url consume client {:num-workers 32})
```

| Option | Default | Description |
|---|---|---|
| `:num-workers` | the number of processors - 1, at least 1 | The number of workers, each of which calls the consume function for a message at a time. |
| `:num-receivers` | `:num-workers` / 10 rounded down, at least 1 | The number of receivers which poll the queue. |
| `:message-channel-size` | 20 * `:num-receivers` | The number of messages kept in the local buffer until workers take them. |
| `:receive-limit` | 10 | The number of messages to receive at a time. 1 to 10. |
| `:consume-limit` | 0 (no limit) | The number of messages processed at the same time. 0 to 1024. See "Concurrency". |
| `:long-polling-duration` | 20 | How long a receiver waits for messages in seconds. 0 to 20. |
| `:exceptional-poll-delay-ms` | 10000 | How long a receiver waits before polling again after an error, in milliseconds. |
| `:stop-timeout-ms` | 0 (doesn't wait) | How long `stop-consumer` waits for messages being processed and the long polling in progress, in milliseconds. See "Stopping a consumer". |
| `:heartbeat` | nil (disabled) | The interval in seconds of extending the visibility timeout of a message being processed. 1 to 43199. See "Heartbeat". |
| `:heartbeat-timeout` | nil | How long the heartbeat of a message continues in seconds, counted from when the message is received. 2 to 43200. Required with `:heartbeat` and must be longer than it. |
| `:visibility-timeout-in-heartbeat` | `:heartbeat` + 1 | The visibility timeout in seconds which a heartbeat sets. Must be longer than `:heartbeat`. |

### Concurrency
A worker doesn't take the next message until the consume function returns,
so `:num-workers` is the limit of the number of consume functions running at the same time.

* The default suits a consume function which uses CPU.
  Set a bigger `:num-workers` when the consume function mostly waits for I/O.
* If the consume function returns before the process is done and calls `respond` or `raise` later,
  for instance in a `go` block, `:num-workers` doesn't limit the concurrency. Set `:consume-limit` to limit it.
  Gluttony can't catch an exception thrown after the consume function returns either,
  so catch it and call `raise` by yourself.

### Heartbeat
If you don't know how long it takes to process a message, set `:heartbeat` and `:heartbeat-timeout`.
Gluttony extends the visibility timeout of a message every `:heartbeat` seconds
until `respond` or `raise` is called for it, or `:heartbeat-timeout` seconds pass.

```clojure
(gluttony/start-consumer queue-url consume client {:heartbeat 30 :heartbeat-timeout 600})
```

A request of a heartbeat which is still in flight when `raise` is called may reach SQS after the request of `raise`
and override the visibility timeout set by it, which changes when the message is delivered next. See [#28](https://github.com/toyokumo/gluttony/issues/28).

See [AWS documents](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/working-with-messages.html)
for more detail.

### Stopping a consumer
Call `stop-consumer` when you no longer need the consumer.

* It stops receivers and workers, and stops the client unless you gave your own one to `make-client`.
* Messages which are received but not passed to the consume function yet are returned to the queue
  by setting their visibility timeout to 0.
* It blocks until those requests are completed, 10 seconds at most. Don't call it inside a `go` block.

By default it doesn't wait for messages being processed or the long polling in progress.
Set `:stop-timeout-ms` to make it wait for the following before it stops the client. It is recommended in production.

* Messages being processed, until the consume function returns, `respond` or `raise` is called
  and its request to SQS is completed. Their heartbeats continue in the meantime.
* The long polling in progress. Messages received by it are returned to the queue.
  Without this, they are not received again until their visibility timeout.

```clojure
(gluttony/start-consumer queue-url consume client {:stop-timeout-ms 25000})
```

* Set it longer than `:long-polling-duration` and shorter than the time your environment gives before killing
  the process, which is 30 seconds by default in Amazon ECS and Kubernetes.
  If your messages take longer, extend that time as well.
* The long polling is not canceled, so `stop-consumer` may take up to `:long-polling-duration` seconds
  even if there are no messages.
* When the time is up, it logs the ids of messages being processed and stops the client.
  The threads of the consume function are not interrupted.
* `stop-consumer` blocks for the longer of `:stop-timeout-ms` and the 10 seconds above at most, not the sum of them.
* If neither `respond` nor `raise` is called for a message, `stop-consumer` waits until the time is up.
* Don't call `stop-consumer` inside the consume function, because it would wait for itself.

`stop-receivers` only stops receiving messages, and messages already received are still processed.
`start-receivers` makes the receivers poll again.

### Logging
Gluttony logs with [tools.logging](https://github.com/clojure/tools.logging).

* WARN: errors of receiving messages, deleting a message and changing the visibility timeout,
  and messages left when `:stop-timeout-ms` passes.
* ERROR: an exception thrown by the consume function.

See [API docs](https://cljdoc.org/d/toyokumo/gluttony/CURRENT) and [CHANGELOG](CHANGELOG.md) for more detail.

## What for?
There already has been [Squeedo](https://github.com/TheClimateCorporation/squeedo) for the same purpose
and it provides nice APIs and work as intended. Gluttony use it as reference so much.

Gluttony deffer from Squeedo in following points.

First, Gluttony only uses asynchronous http requests, through either `SqsAsyncClient` of AWS SDK for Java 2.0
or aws-api, but Squeedo depends on [AmazonSQS](https://docs.aws.amazon.com/AWSJavaSDK/latest/javadoc/index.html) interface
instead of [AmazonSQSAsync](https://docs.aws.amazon.com/AWSJavaSDK/latest/javadoc/index.html) and
doesn't depend on AWS SDK Ver2 but Ver1.11.

Second, Gluttony does focus on being as a consumer, so doesn't have APIs such as creating a new queue
or setting attributes.

## Development
### Requirements
* JDK, [Clojure CLI](https://clojure.org/guides/install_clojure), [clj-kondo](https://github.com/clj-kondo/clj-kondo) and [cljstyle](https://github.com/greglook/cljstyle).
  If you use [mise](https://mise.jdx.dev/), `mise install` installs the versions written in `mise.toml`.
* Docker, to run [ElasticMQ](https://github.com/softwaremill/elasticmq) as a local SQS.

### Test
```shell
make docker-up   # start ElasticMQ on localhost:9324
make test
make docker-down
```

The tests use the queue and the endpoint written in `dev-resources/test-config.edn`.
You can change the queue name with the `FIFO_QUEUE_NAME` environment variable.

### Lint
```shell
make lint
```

## License

Copyright 2024 TOYOKUMO,Inc.

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
