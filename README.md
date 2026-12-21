# Gluttony
A consumer library using [core.async](https://github.com/clojure/core.async)
based on AWS SQS.

You can use this library with Standard queue but it is almost designed for FIFO queue.

[![Build and Test](https://github.com/toyokumo/gluttony/actions/workflows/build-and-test.yml/badge.svg)](https://github.com/toyokumo/gluttony/actions/workflows/build-and-test.yml)
[![cljdoc badge](https://cljdoc.org/badge/toyokumo/gluttony)](https://cljdoc.org/d/toyokumo/gluttony/CURRENT)
[![Clojars Project](https://img.shields.io/clojars/v/toyokumo/gluttony.svg)](https://clojars.org/toyokumo/gluttony)

## Installation
To install, add the following to your project `:dependencies`:

[![Clojars Project](https://clojars.org/toyokumo/gluttony/latest-version.svg)](https://clojars.org/toyokumo/gluttony)

Gluttony doesn't depend on a specific AWS client library,
so add the dependencies of the SQS client you use as well.

| SQS client | Namespace | Dependencies to add |
|---|---|---|
| [AWS SDK for Java 2.0](https://github.com/aws/aws-sdk-java-v2) | `gluttony.record.aws-sqs-client` | `software.amazon.awssdk/sqs` |
| [aws-api](https://github.com/cognitect-labs/aws-api) | `gluttony.record.cognitect-sqs-client` | `com.cognitect.aws/api`, `com.cognitect.aws/endpoints`, `com.cognitect.aws/sqs` and `camel-snake-kebab/camel-snake-kebab` |

## Usage
### Basis
Gluttony mainly offer two APIs, `start-consumer` and `stop-consumer`.

`start-consumer` makes a consumer instance.
It has some `go-loop` processes internally and they receive messages from AWS SQS
and invoke your `consume` function.

`stop-consumer` takes a consumer created by `start-consumer`, and stop all processes and the client
if you don't provide it.

After calling `stop-consumer`, the consumer doesn't make a new `consume` function call.
Messages which are already received but not consumed yet are returned to the queue
by setting their visibility timeout to 0.
`stop-consumer` blocks until those requests are completed (10 seconds at most),
so don't call it inside a `go` block.

However, it doesn't immediately stop long polling access to AWS SQS.
If the client is already stopped when long polling returns, the acquired messages can't be returned
and become "invisible messages" until the visibility timeout elapses.

To prevent that, call `stop-receivers` before calling `stop-consumer` and wait for the number of seconds specified by `long-polling` option (default: 20).

```clojure
(require '[clojure.core.async :as a]
         '[gluttony.core :as gluttony]
         '[gluttony.record.aws-sqs-client :as g.client])

(defn consume
  "Your consume function takes three arguments.
  `message` is a instance received from SQS.
  You MUST call `respond` which is 2nd argument or `raise` which is 3rd argument.
  respond delete the message from the SQS, so call it when your process has done successfully.
  raise doesn't delete the message but change the limit of time that the message can be seen
  from other receivers. raise takes zero or one argument, which control the limit of time.
  default limit is zero, which means that retry will be executed as soon as possible."
  [message respond raise]
  (let [success? (do-my-computation-use-cpu message)]
    (if success?
      (do (respond)
          (println "success!"))
      ;; You can pass to the raise a integer determines retry delay seconds
      (raise))))

(def queue-url "https://...")

(defonce consumer (atom nil))

;; Start consumer connects to assigned queue
(reset! consumer (gluttony/start-consumer queue-url consume (g.client/make-client)))

;; Stop receiver and worker
(when @consumer
  (gluttony/stop-consumer @consumer)
  (reset! consumer nil))
```

`start-consumer` can take some optional arguments which control consumer work
such as the number of worker processes, long polling duration and so on.
See [API docs](https://cljdoc.org/d/toyokumo/gluttony/CURRENT) for detail.

### Blocking operations in the consume function
The consume function may perform blocking operations, such as calling a database or an HTTP API synchronously.
Gluttony calls it in an ordinary thread (`clojure.core.async/thread`), not in a `go` block.

A worker doesn't take the next message until the consume function returns,
so `:num-workers` is the limit of the number of consume functions running at the same time.
Its default is the number of processors - 1, which may be too small when the consume function mostly waits for I/O.
Set a bigger `:num-workers` in that case.

```clojure
(gluttony/start-consumer queue-url consume (g.client/make-client) {:num-workers 32})
```

The consume function may also return before the process is done and call `respond` or `raise` later,
for instance in a `go` block. Note the following points in that case.

* `:num-workers` doesn't limit the number of messages processed at the same time. Set `:consume-limit` to limit it.
* Gluttony can't catch an exception thrown after the consume function returns.
  Catch it and call `raise` by yourself, otherwise neither `respond` nor `raise` is called.

### Heartbeat
If you don't know how long it takes to process a message, pass `:heartbeat` and `:heartbeat-timeout` options.

Then Gluttony extends the message visibility per `:heartbeat` seconds to `:heartbeat + 1` seconds.
(Extended seconds is configurable by `:visibility-timeout-in-heartbeat` option)

See [AWS documents](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/working-with-messages.html) 
for more detail. 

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
