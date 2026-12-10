# The denominator of the cache hit rate

If the global tokens add up but the hit rate of conversations that mix providers is low, first check whether the model adapter still keeps the reporting state of the cache fields. Some responses only provide input and output, while others explicitly return a cache read count of zero. Once both are converted to the same integer, old run summaries cannot tell them apart.

The conversation panel adds up hit tokens per request, and counts toward the denominator only the input of requests that explicitly reported cache. When checking, mix three kinds of replies: a hit, an explicit zero hit, and not reported. The input of an unreported request should still add to the conversation's consumption. Old summaries can fill in a lower bound for the cumulative usage; when the coverage can't be confirmed, keep it as unknown.

The regression entry points are `MeteredModelTest.conversationUsesReportedCacheDenominatorAndLatestMainContext` and `StreamingModelsTest.anthropicStreamTakesCumulativeUsageFromMessageDelta`. The former checks weighting across different input lengths and side calls; the latter checks that the streaming protocol tells a zero hit apart from a missing field. This conclusion applies to inference requests already metered within the conversation.

Verified once: the mixed-reporting unit test got 1,300 input tokens, of which the cache covered 400 and hit 80, a hit rate of 20%. Two rounds of scripted conversation on a OnePlus phone additionally verified refreshing during the run and reopening after it ended; that real-device test case uses fixed usage and was not connected to an online provider.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
