# Test plan

What the tests prove, where, and how to run them. Requirements are taken from the brief (Problem 1, Virtual Card Issuance).

The main risk in this service is money: a wrong balance, a payment made twice, or history that does not match. Most of the effort therefore goes into real transactions and real concurrency on a real PostgreSQL. Mocks are used only for logic that does not depend on the database.

## Run the tests

Docker must be running for all of these, including the unit tests, because the build generates jOOQ code from a PostgreSQL container. Docker Compose is not needed.

```bash
./mvnw test      # unit and web slice tests (*Test)
./mvnw verify    # everything, including integration tests (*IT)
```

One class or method:

```bash
./mvnw test -Dtest=CardTest

./mvnw verify -Dit.test=PaymentServiceIT -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false
./mvnw verify -Dit.test='PaymentServiceIT#hundredConcurrentSpends*' -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false
```

`-Dtest=NoSuchTest` skips the unit tests. Reports are written to `target/surefire-reports` and `target/failsafe-reports`.

## Test layers

| Layer | What it checks | Uses | Classes |
|---|---|---|---|
| Unit | Business rules, and service logic with mocked repositories | JUnit, Mockito | `CardTest`, `TransactionTest`, `MoneyTest`, `MoneyUtilTest`, `RequestHashTest`, `CardServiceTest`, `PaymentServiceTest`, `InitialLoadRecorderTest`, `TransactionHistoryServiceTest`, `IdempotencyServiceTest`, `StoredMoneyModuleTest`, `OutboxPublisherTest`, `ActivityListenerTest`, `RequestIdFilterTest` |
| Web slice | Validation, status codes, error format, rate limiting | `@WebMvcTest`, MockMvc, mocked services | `CardControllerTest`, `TransactionControllerTest`, `RateLimitFilterTest` |
| Persistence slice | Each query against the real schema. Every test rolls back | `@JooqTest`, PostgreSQL container | `CardRepositoryIT`, `TransactionRepositoryIT`, `IdempotencyRepositoryIT` |
| Integration | Real commits, rollbacks and database constraints | `@SpringBootTest`, PostgreSQL container | `ContextLoadsIT`, `SchemaIT`, `CardServiceIT`, `TransactionHistoryServiceIT`, `PaymentServiceIT`, `CardExpiryIT`, `OutboxIT`, `OutboxRepositoryIT` |
| HTTP | The running application, from request to database | Real Tomcat, PostgreSQL container | `VirtualCardApiIT`, `ObservabilityIT`, `RequestLimitsIT` |
| Kafka | Publishing, consuming and outages | PostgreSQL and Kafka containers | `OutboxPublisherIT`, `AuditConsumerIT`, `KafkaOutageIT` |

Two techniques are used across these layers:

- **Concurrency.** Up to 100 threads are released at the same moment against one card or one key. Each call runs in its own transaction, on the same connection pool as production.
- **Reconciliation.** After each concurrency scenario in `PaymentServiceIT`, `LedgerReconciler` compares the card's balance with the sum of its ledger. A lost or duplicated update makes them differ.

## Business constraints

### A card's balance can never go below zero

| Proof | Test |
|---|---|
| 100 simultaneous spends with funds for 50: exactly 50 succeed, 50 are declined, and the balance ends at 0 | `PaymentServiceIT.hundredConcurrentSpendsWithFundsForFiftyNeverOverdraw` |
| Mixed simultaneous spends and top-ups never go negative and add up exactly | `PaymentServiceIT.concurrentSpendsAndTopUpsAddUp` |
| The whole balance can be spent, but not a cent more | `CardTest.Debit.approvesExactBalanceLeavingZero`, `CardTest.Debit.declinesWhenAmountExceedsBalance` |
| The conditional update changes nothing when funds are short | `CardRepositoryIT.debitIsEmptyAndChangesNothingForInsufficientFunds` |
| The database refuses a negative balance, even if the code is wrong | `SchemaIT.rejectsInsertWithNegativeBalance`, `SchemaIT.rejectsUpdateThatTakesBalanceBelowZero` |
| A card cannot be created with a negative balance | `CardTest.Creation.rejectsNegativeBalance`, `CardControllerTest.createRejectsInvalidBody` |

### All financial operations are idempotent

| Proof | Test |
|---|---|
| 20 simultaneous requests with one key charge once and all get the same result | `PaymentServiceIT.concurrentReplaysOfTheSameKeySpendOnce` |
| 20 simultaneous creations with one key create one card | `CardServiceIT.concurrentRequestsWithTheSameKeyCreateOneCard` |
| Over HTTP, a repeated request gets the same status and body, for a success and for a decline | `VirtualCardApiIT.cardLifecycle` |
| A decline is replayed as the same decline, even after a top-up | `PaymentServiceIT.declineSurvivesCommitAndReplaysAsTheSame422` |
| A replayed creation returns the card as it was created | `CardServiceIT.replayReturnsTheCardAsCreatedEvenAfterItChanged` |
| Using a key again for another amount or another card is a conflict | `PaymentServiceIT.sameKeyWithDifferentBodyConflicts`, `PaymentServiceIT.sameKeyOnDifferentCardConflicts`, `CardServiceIT.sameKeyWithDifferentRequestConflicts` |
| The request that loses a race returns the winner's result | `IdempotencyServiceTest.returnsWinnersResultAfterLosingRace` |
| A failed request leaves the key unused | `PaymentServiceIT.unknownCardIsNotFoundAndTheKeyStaysUnused` |
| The header is required | `TransactionControllerTest.requiresIdempotencyKey`, `CardControllerTest.createRequiresIdempotencyKey` |
| 10 and 10.00 count as the same request | `PaymentServiceTest.requestHashCoversOperationCardAndAmountButNotScale`, `CardServiceTest.requestHashDependsOnNameAndAmountButNotScale` |

### Spending and top-ups are only possible on active cards

| Proof | Test |
|---|---|
| Both are declined on blocked and closed cards | `PaymentServiceIT.spendAndTopUpAreDeclinedOnInactiveCard` |
| The conditional update changes nothing on such a card | `CardRepositoryIT.debitIsEmptyAndChangesNothingForInactiveCard`, `CardRepositoryIT.creditIsEmptyAndChangesNothingForInactiveCard` |
| Over HTTP: block, payments declined, unblock, payment accepted | `VirtualCardApiIT.cardLifecycle` |
| Only allowed status changes work, and closed is final | `CardTest.StatusChange.allowsTransition`, `CardTest.StatusChange.forbidsLeavingClosed`, `CardRepositoryIT.closedCardCannotBeReopened` |
| An expired card is declined from the exact moment it expires | `CardExpiryIT.cardWorksUntilItExpiresAndIsDeclinedBeforeTheJobHasRun` |

### Each card type follows its rules

| Proof | Test |
|---|---|
| A standard card stays active after a spend and can be topped up | `CardTest.Types.standardCardStaysActiveAfterASpendAndCanBeToppedUp`, `CardRepositoryIT.standardCardStaysActiveAfterASpend` |
| A single-use card is closed by the same statement as its spend | `CardTest.Types.singleUseCardSpendsOnceAndThenCloses`, `CardRepositoryIT.singleUseCardIsClosedByTheSameStatementAsItsSpend` |
| Of 20 simultaneous spends on a single-use card, exactly one is approved | `PaymentServiceIT.singleUseCardApprovesExactlyOneOfManySimultaneousSpends` |
| A single-use card cannot be topped up; the decline is recorded | `CardTest.Types.singleUseCardCannotBeToppedUp`, `CardRepositoryIT.singleUseCardCannotBeToppedUpAndADeclinedSpendLeavesItOpen`, `PaymentServiceIT.singleUseCardTopUpIsDeclinedAndRecorded` |
| A single-use card must be funded when it is created | `CardServiceTest.singleUseCardMustBeFundedWhenCreated`, `CardControllerTest.createRejectsSingleUseCardWithoutFunds` |
| Unknown types are refused by the API and the database | `CardControllerTest.createRejectsUnknownType`, `SchemaIT.cardTypeIsLimitedToTheKnownTypes` |
| The same key for another card type is a conflict; cards stored before types existed are standard | `PaymentServiceIT.sameKeyForAnotherCardTypeConflicts`, `CardTest.Types.cardStoredWithoutATypeIsStandard` |
| Each rule does what it says, and each type is the rules it lists | `CardRuleTest`, `CardTest.Types.eachTypeIsTheRulesItLists`, `CardTest.Types.aTypeAnswersWithItsRules` |
| Over HTTP: top-up declined, one spend, then closed | `VirtualCardApiIT.singleUseCardPaysOnceThenCloses` |

### A card holds one currency, and payments in another are declined

| Proof | Test |
|---|---|
| Amounts in different currencies are never added, subtracted or compared | `MoneyTest.refusesToMixCurrencies` |
| A spend or top-up in another currency is declined and kept in the ledger, and the balance is unchanged | `CardTest.Debit.declinesPaymentInAnotherCurrency`, `CardTest.Credit.declinesTopUpInAnotherCurrency`, `PaymentServiceIT.paymentInAnotherCurrencyIsDeclinedAndRecorded` |
| The conditional update changes nothing for another currency | `CardRepositoryIT.debitAndCreditAreEmptyAndChangeNothingForAnotherCurrency` |
| A card in USD spends, tops up and reconciles in USD | `PaymentServiceIT.dollarCardSpendsAndTopsUpInDollars`, `TransactionRepositoryIT.sumIsInTheCardsCurrency` |
| The database refuses unsupported currencies, and a successful ledger row in another currency than its card's | `SchemaIT.currencyIsRequiredAndLimitedToTheSupportedCodes`, `SchemaIT.rejectsSuccessfulTransactionInAnotherCurrencyThanTheCard` |
| Unsupported or missing currencies are a 400; a new card without one is in EUR | `TransactionControllerTest.rejectsUnsupportedCurrency`, `TransactionControllerTest.requiresCurrency`, `CardControllerTest.createRejectsUnsupportedCurrency`, `CardControllerTest.createReturns201WithLocation` |
| The same key with another currency is a conflict | `PaymentServiceIT.sameKeyWithDifferentCurrencyConflicts` |
| Requests stored before currencies existed still replay | `RequestHashTest.euroAmountHashesAsBeforeCurrenciesExistedAndOtherCurrenciesDiffer`, `StoredMoneyModuleTest.readsABareNumberStoredBeforeCurrenciesAsEuros`, `CardServiceIT.replayStillWorksForACardStoredBeforeCardsHadAnExpiryDate` |
| Over HTTP: a payment in USD on a EUR card is declined | `VirtualCardApiIT.cardLifecycle` |

### Correct behaviour with many simultaneous users

| Proof | Test |
|---|---|
| The concurrency tests listed under balance and idempotency | `PaymentServiceIT`, `CardServiceIT` |
| A failure halfway through a payment undoes all of it | `PaymentServiceIT.failureAfterTheBalanceChangedRollsEverythingBack`, `CardServiceIT.failureAfterTheCardIsInsertedRollsEverythingBack` |
| A decline is kept, not rolled back | `PaymentServiceIT.declineSurvivesCommitAndReplaysAsTheSame422` |
| The reconciliation check itself notices a wrong balance | `PaymentServiceIT.reconcilerReportsBalanceThatDoesNotMatchTheLedger` |
| The expiry job does not wait for a card that is being used | `CardExpiryIT.jobSkipsACardThatIsInUseAndClosesItNextTime` |
| Two publishers do not take the same events | `OutboxRepositoryIT.anotherInstanceSkipsLockedEventsAndTheirSuccessors` |

### Scaling to thousands of users

The automated tests show that the result is correct under concurrency, not how many users the service can handle. A load test, whose [results](load-test/README.md) are kept for reference, measured that once. On one laptop it reached 8,775 concurrent users with mixed requests, 7,500 with payments only, and 450 with payments on a single card. It was also used to choose the connection pool size. Its scripts are not part of the repository. The README covers growing further under [Scaling](README.md#scaling).

The limits that protect the service are tested automatically:

| Proof | Test |
|---|---|
| Pool size (40, chosen with the load test), connection timeout and transaction timeout are applied | `ContextLoadsIT.databaseLimitsAreApplied` |
| History is returned in pages of at most 100 | `TransactionControllerTest.listRejectsInvalidPaging`, `TransactionControllerTest.listDefaultsToTheFirstTwenty` |

## Functional requirements

| Requirement | Test |
|---|---|
| Create a card | `CardControllerTest.createReturns201WithLocation`, `CardServiceIT.createsCardWithInitialLoadAndIdempotencyRecord`, `InitialLoadRecorderTest.recordsTheInitialBalanceAsASuccessfulLoad` |
| Spend, with an error if funds are insufficient | `PaymentServiceIT.spendAndTopUpChangeBalanceAndLedger`, `TransactionControllerTest.declineReturns422WithReasonAndTransactionId` |
| Top up | `PaymentServiceIT.spendAndTopUpChangeBalanceAndLedger`, `TransactionControllerTest.approvedTopUpReturns201WithTransaction` |
| Card details with the current balance | `CardControllerTest.getReturnsCard`, `VirtualCardApiIT.cardLifecycle` |
| Transaction history, newest first, with stable pages | `TransactionRepositoryIT.returnsPagesNewestFirst`, `TransactionRepositoryIT.pagesDoNotOverlapWhenTimestampsAreEqual`, `TransactionHistoryServiceIT.listsTransactionsInPagesNewestFirst` |
| Card can be active, blocked or closed | `CardRepositoryIT.changesStatusWhenAllowed`, `CardControllerTest.changeStatusReturnsCard` |
| Transaction can be successful, declined or pending | `TransactionTest`, `TransactionRepositoryIT`. No operation creates `PENDING` yet |
| Amounts are positive, have at most two decimal places and respect the maximum | `TransactionControllerTest.rejectsInvalidAmount`, `TransactionControllerTest.acceptsTheSmallestAmountAndTheConfiguredMaximum`, `MoneyUtilTest` |
| Unknown card gives 404 on every endpoint | `VirtualCardApiIT.unknownCardIs404Everywhere` |
| History cannot be changed or deleted | `SchemaIT.rejectsUpdateOfTransaction`, `SchemaIT.rejectsDeleteOfTransaction` |

## Logging and metrics

| Requirement | Test |
|---|---|
| Work is counted once, replays are not counted again, and Prometheus can read it | `ObservabilityIT.countsCommittedWorkOnceAndExposesItToPrometheus` |
| Outcomes are logged as JSON with the request id and without cardholder names | `ObservabilityIT.logsOutcomesAsJsonWithTheRequestIdAndNoCardholderName` |
| Database errors do not reveal cardholder names | `ObservabilityIT.databaseErrorsDoNotQuoteTheCardholderName` |
| Unexpected errors do not reveal internals to the client | `CardControllerTest.unexpectedErrorIs500WithoutInternalDetails` |

## Bonus features

| Feature | Proof | Test |
|---|---|---|
| Asynchronous auditing | An event is stored exactly when the change commits | `OutboxIT.createdCardIsInTheOutboxAfterCommit`, `OutboxIT.paymentsAreInTheOutboxInOrderIncludingDeclines`, `OutboxIT.rollbackRemovesTheEvent` |
| | Events reach Kafka in order, with the card id as key | `OutboxPublisherIT.eventsReachTheTopicInOrderKeyedByCardAndAreMarkedPublished` |
| | Payments work while Kafka is down, and events follow once it is back | `KafkaOutageIT.paymentsWorkWithoutKafkaAndEventsAreSentOnceItIsBack` |
| | An event delivered twice is stored once | `AuditConsumerIT.eventDeliveredTwiceIsStoredOnce` |
| | An invalid message goes to the dead-letter topic without blocking the next | `AuditConsumerIT.invalidMessageGoesToTheDeadLetterTopicWithoutBlockingTheNext` |
| Card expiry | The job closes expired cards in batches, and nothing else. The tests move the clock | `CardExpiryIT.jobClosesAllExpiredOpenCardsInBatchesAndNothingElse` |
| Protection against overuse | A burst gets 429 with `Retry-After` | `RateLimitFilterTest.burstBeyondTheLimitGets429` |
| | Changing the API key does not avoid the limit | `RateLimitFilterTest.changingTheApiKeyDoesNotAvoidTheLimitOfTheAddress` |
| | `X-Forwarded-For` is believed only from a trusted proxy | `RequestLimitsIT.trustedProxyTellsClientsApart`, `RequestLimitsIT.FromAnUntrustedAddress.forwardedAddressIsIgnored` |
| | Large bodies get 413, even without a declared length | `RateLimitFilterTest.largeBodyGets413`, `RequestLimitsIT.chunkedBodyIsLimitedWhileItIsRead` |
| Testcontainers | Used by every `*IT` class, and by the build itself | |

## Not covered

- **Repeatable load testing, endurance and production capacity.** The load test was run once, briefly, on one machine, with a database that started empty, and its scripts are not included.
- **Several application instances.** Tests simulate a second instance with a second transaction, not a second process.
- **Database outage or failover.** The timeouts are checked as configuration, not by stopping PostgreSQL.
- **Code coverage.** It is not measured. The tables above are used instead to find gaps.
- **`docker-compose.yml`.** The tests start their own containers, so the local setup is only checked by running it.
