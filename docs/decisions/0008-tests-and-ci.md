# Milestone 6: Tests and CI

**Most tests use a real Postgres, Kafka and Redis.** Relay's risks are in row locks, queues and timing. A mock would only repeat what we believe about them. Testcontainers starts all three for each run. The cost is time: `./mvnw verify` takes about a minute and a half. Mocks are used only for failures that are hard to cause for real, such as a crash in the middle of a send.

**All tests share one running app, and each test creates its own tenant.** Starting the app for every test class would take far longer. New tenants also keep the tests apart, just as they keep customers apart. The cost is that no test may assume that the database is empty.

**At least 80% of lines and branches in every package.** An average would let a well-tested module hide a weak one. Branches count too, because a line can be covered although its error case never ran. JaCoCo checks this in `./mvnw verify`, so the build fails on a laptop and in CI alike. Nothing is excluded except the class with `main`. Coverage only shows what no test reaches, not whether the tests are good, so important protections are also broken on purpose to see a test fail.

**The image contains the jar that was tested.** CI hands the jar from the test job to the image job instead of building it again, so what runs is exactly what was tested. The cost is that `docker build` needs `./mvnw package` first.

**The image holds nothing but Relay.** `.dockerignore` lets only the jar in, so `.env` can't end up in it by accident. Relay doesn't run as root and can't change its own files. On shutdown it gets 30 seconds, because a send can take 10.

**The container gets 640 MB.** Under load, Relay used 475 to 510 MB. Classes, compiled code and other fixed parts take about 310 MB of that, so a smaller heap saves little. With 512 MB, Docker could have killed it at any time.

**One smoke test sends an event through the finished image.** The other tests turn off the timers and the automatic start of the Kafka listeners, so that each test decides what happens when. Only the smoke test sees the app with its real settings. The subscriber fails once, so the retry has to work too. It is slow, so all details stay in the other tests.

**CI can't change anything and knows no secrets.** Its token may only read, and the smoke test makes up its own keys. Pull requests from strangers are therefore safe to build. The actions are pinned to commits, because a tag could later point to harmful code. The cost is updating them by hand.

**`main` only changes through a pull request with green CI, for the owner too.** A rule with exceptions protects nothing. It doesn't ask for a second person's approval, because there is none. The cost is that even a typo needs a pull request.

**Known gaps.** The image isn't published anywhere, and CI builds it only for x86. On a Mac with Apple Silicon, `docker compose --profile app up --build` builds the ARM version.
