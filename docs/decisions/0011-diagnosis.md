# Milestone 8: AI diagnosis

**Relay uses Google's Gemini, not a model on the same machine.** The plan was Ollama with a small local model. That needs about 2 GB of memory, which an 8 GB laptop doesn't have next to Kafka and Postgres, and larger models give better answers. The cost is that data leaves the machine and that Relay depends on Google for this one feature.

**The AI only gets numbers and Relay's own words.** For up to 20 failures, it sees the status code, the kind of failure from a fixed list, the response time and how long ago it was. The class that holds this, `Evidence`, has no field for text. So a payload, URL or secret can't get into the prompt by mistake, and a subscriber can't put instructions for the AI into an error message. The cost is that the AI doesn't see a subscriber's own error message, even when it would help.

**No delivery waits for Google.** After a failure, Relay only notes down that a diagnosis is needed, and a background job asks for it. While Google never answered, deliveries were as fast as without diagnoses. If the job can't note it down, it logs a warning and the delivery goes on.

**Failures are counted from the saved attempts.** The circuit breaker counts too, but only for its own instance, and it forgets everything on a restart. Attempts that were skipped, or that failed because of Relay itself, say nothing about the endpoint and don't count. The cost is one more index on the largest table.

**Two instances never ask twice.** A lock in Postgres makes sure that only one instance at a time adds a request, so the limits are exact too. The job takes a request and sets the time of its next try in the same step. If that instance dies, another one continues.

**There are three limits, because each request can cost money.** One per endpoint per hour, 10 per tenant per day and 100 per day for everyone. The second one keeps a tenant from using up the third. If an endpoint still fails in the same way as before, Relay doesn't ask again, because the answer would be the same.

**An answer must have the right form.** Gemini is told to answer with a summary, a likely cause and one to three steps. Relay checks the form and the length, and otherwise counts it as a failed try. It can't check whether the advice is right, so the API says that an AI wrote it and shows the failures it is based on.

**After an error, Relay tries twice more, then stops.** The pauses are one and five minutes. After any error, the instance leaves Google alone for a minute, so an outage doesn't use up the tries of every endpoint.

**Spring AI is between Relay and Google's library.** Only `GeminiClient` knows which AI it is, so another provider means changing one class. The cost is about 40 more libraries, which make the jar 28 MB larger. Relay doesn't use Spring AI's starter, because that needs a key at startup, and Relay must also run without one.

**Is AI needed here at all?** For an endpoint that always answers 401, a fixed table of explanations would do. It is more useful when the pattern matters, such as timeouts first and then 503, which points to a server that is running out of something.

## What it costs in speed

Relay now manages about 10% fewer events per second. The goal was to lose at most 10%, and the measured loss is 10.3%, so it was narrowly missed. The project's owner accepted that.

| | Three runs of `intake`, in events per second | Middle |
| --- | --- | --- |
| Before (`v0.7`) | 800, 975, 1100 | 975 |
| With diagnoses | 800, 875, 950 | 875 |

Two more runs with diagnoses reached 775 and 800. They were repeated because the disk was slow right after them. If they counted, the middle would be 800.

The size of the loss is uncertain, because the runs of one version differ by more than the two versions do. The likely reason is the extra index, which every attempt now updates, but that wasn't tested on its own. [The raw results](../load-test/diagnosis) are from Dec 25, 2026.

## Are the answers any good?

`scripts/check-diagnoses.sh` asks the real model about eight typical problems, three times each. A person then has to read the answers, because a program can't tell whether advice is harmful. The goal was that at least 22 of 24 name the right cause and none gives harmful advice.

| Round | Right cause | Harmful advice | What changed afterwards |
| --- | --- | --- | --- |
| 1 | 21 | none | Three answers only repeated the status. The prompt now asks what usually leads to it. |
| 2 | 24 | 2 | For a redirect, two answers suggested turning off the redirect to HTTPS. The prompt now says that this is never the cause, and forbids such advice. |
| 3 | 24 | none | But then the demo got an answer to a 401 that said to "allow unauthenticated POST requests". The prompt now says to check Relay's signature instead, and forbids such advice. |
| 4 | 24 | none | |

[The answers of round 4](../diagnoses/gemini-3.5-flash-lite.json) are from Dec 25, 2026, with `gemini-3.5-flash-lite`. The numbers in the table are from reading them. The script itself only counted 22 in round 4, because it looks for certain words and two correct answers used others. Most answers took one to five seconds. Google was sometimes overloaded and answered 503; trying again helped each time.

This shows that the prompt works for these eight cases. It was improved with the same cases, so it says less about others. And round 3 shows that bad advice can be rare enough to slip through 24 answers. That is why the API marks every answer as written by an AI.
