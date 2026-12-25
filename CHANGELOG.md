# Change Log

## [Unreleased]

## 0.8.183
### Added
* Add `:stop-timeout-ms` option. `stop-consumer` waits for messages being processed, including the requests of
  `respond` and `raise`, and for the long polling in progress before stopping the client, for this duration at most.
  Heartbeats of the messages continue in the meantime.
  The default is 0, which means that it doesn't wait for them as before.

## 0.7.177
### Fixed
* Fixed the API documents not being built on cljdoc. The dependencies of the SQS clients are written to `pom.xml`
  as optional dependencies, which are not transitive, so you still need to add them by yourself.

## 0.7.174
### Fixed
* Fixed receivers not stopping when `stop-consumer` is called after `stop-receivers`.
* Fixed messages left in the local buffer being consumed after `stop-consumer` is called.
* Fixed `respond` and `raise` taking extra signs of `:consume-limit` when they are called at the same time for a message.
* Fixed a receiver stopping forever when a request to receive messages never returns with
  `gluttony.record.cognitect-sqs-client`. The default HTTP client of aws-api has no timeout for a request,
  so the client gives up a request which does not return in the long polling duration + 30 seconds and returns an error.
  Messages received after that are released.
* Fixed a receiver calling `receive-message` repeatedly without any delay when the channel is closed without a result.
* `gluttony.record.aws-sqs-client`: `receive-message` returned `:message` instead of `:messages` on an error.

### Changed
* Errors which used to be ignored silently are logged now.
  * WARN: errors of receiving messages, of deleting a message by `respond`, and of changing the visibility timeout
    by `raise` and heartbeat.
  * ERROR: an exception thrown by the `consume` function. The message is raised as before.
* `stop-consumer` sets the visibility timeout of messages left in the local buffer to 0,
  so that they can be received again immediately. It blocks until those requests are completed (10 seconds at most),
  so it must not be called inside a `go` block any more.
* The `consume` function is called in a thread of `clojure.core.async/thread`, not in a `go` block,
  so it may perform blocking operations whatever executors core.async is configured with.
  A worker still waits for it to return, so `:num-workers` limits the concurrency as before.
* `gluttony.record.aws-sqs-client`: `:error` is the exception thrown by AWS SDK (e.g. `SqsException`, `SdkClientException`),
  not the `java.util.concurrent.CompletionException` wrapping it.
* Bump library versions.

## 0.6.142
### Fixed
* Fixed the heartbeat not running while a message is waiting to be consumed.

### Changed
* Bump library versions.

## 0.6.130
### Breaking Changes
* Make the `client` argument mandatory.

#### Migration
Rewrite start-consumer like below.
```clojure
;; before (using default client)
(gluttony/start-consumer queue-url consume {:num-workers 1})

;; before (using custom client)
(gluttony/start-consumer queue-url consume {:client client :num-workers 1})

;; after (using default client)
(require '[gluttony.record.cognitect-sqs-client :as g.client])
(gluttony/start-consumer queue-url consume (g.client/make-client) {:num-workers 1})

;; after (using custom client)
(require '[gluttony.record.cognitect-sqs-client :as g.client])
(gluttony/start-consumer queue-url consume (g.client/make-client client) {:num-workers 1})
```
And add api packages `com.cognitect.aws/api`, `com.cognitect.aws/endpoints` and `com.cognitect.aws/sqs` to dependencies.
`gluttony.record.cognitect-sqs-client` also requires `camel-snake-kebab/camel-snake-kebab`, which is no longer a dependency of gluttony.

### Added
* AWS API clients other than [aws-api](https://github.com/cognitect-labs/aws-api) (`com.cognitect.aws/api`) are now available.
** [aws-api](https://github.com/cognitect-labs/aws-api) is still available as `gluttony.record.cognitect-sqs-client`.
** [AWS SDK for Java 2.0](https://github.com/aws/aws-sdk-java-v2) is available as `gluttony.record.aws-sqs-client`.
** If you want to use other clients, you can implement `gluttony.protocols/ISqsClient`.

## 0.5.106
### Changed
* Bump library versions.

## 0.5.99
### Added
* Add `:visibility-timeout-in-heartbeat` option to control visibility timeout in heartbeat mode.

## 0.4.91
### Fixed
* Fixed `respond` and `raise` not to take extra signs when these functions are called more than once.

## 0.4.87
### Changed
* Updated to use Clojure CLI instead of Leiningen.
* Add `start-receivers` and `stop-receivers` functions.

## 0.3.2
Update dependencies (#6).

## 0.3.1
Fix order to make a sign of consuming.

## 0.3.0
Bump library versions.
Add `:consume-limit` option.

## 0.2.0
Add heartbeat suppoert.

## 0.1.0
Initial release.
