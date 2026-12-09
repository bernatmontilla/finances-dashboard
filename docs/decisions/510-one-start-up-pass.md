# #510: one start-up pass, no second thread

`CleaningService` had its own `@EventListener(ApplicationReadyEvent)` that ran `rederive()` on a thread named
`clean-transactions`, beside the ordered pass of `finances.sync.StartUpCatchUp` (#378). That pass already begins with
`CategoryService.startUpPass()`, whose first step is `rederive()`, so the second thread did the same work at the same time.

Decision: the listener is removed. `StartUpCatchUp` is the only start-up work; `rederive()` is `synchronized`, so the
start-up pass, a sync and an import still never derive at the same time. Transfers, categories and fixed costs read the clean
fields, so deriving them first, in the same thread, is the order that matters.

Left as it was: the information line "Derived the clean fields of N transactions" is gone with the thread (the count was only
logged there). Nothing else logs more or less. Guard: `CleaningServiceTest.theServiceStartsNoThreadOfItsOwn`.
