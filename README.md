# Paper Plane

A personal Android app that watches flight prices from a home airport to a few destinations and sends a notification when a fare drops far below its usual price. Everything runs on the phone.

## How it finds deals

1. Quick prices for every day in the travel window come from Skiplagged's calendar (one request per 60 days).
2. For each travel date, the usual price is the middle price for dates within 15 days of it, seen in checks from the last 45 days. On the first day it uses that day's prices.
3. A fare is a deal at 30% below usual, or whatever percentage you set for that airport. A dollar limit replaces the percentage. Deals are confirmed with a live search before they count.
4. A route alerts once a week per travel month, unless the price drops another 5%.

Your own usual price for a route, set under DETAILS, replaces the one from step 2. One way there, one way home and return have separate ones.

One-way flights can be watched there, home or both. Each direction is a check of its own, with its own box, usual price and alerts.

For a return with a range of nights, the quick prices and the usual price are for the middle of the range. The app then compares every stay in the range for the best departure dates.

The Google button searches Google Flights for the same trip. A one-way hidden-city ticket is searched to its real last stop, because that is the ticket being sold. Round trips made of separate tickets may cost more there.

Every airport has its own travel dates, trip type, stops and hidden-city setting.

With "hidden-city off" or a stop limit, the quick prices don't apply because they include every kind of flight. The app then also searches live on 3 dates spread over the travel window, and uses the middle of those prices as the usual one. Later checks add other dates, so it gets steadier.

## Fare source

Prices come from Skiplagged's public server for assistants, https://skiplagged.github.io/mcp/. It is free, needs no key, and limits requests. The app stays at 8 requests a minute and 40 an hour or fewer. The real hourly limit is not published, so 40 is a guess.

When a check is cut short, by a limit or a lost connection, what it found is kept and shown as a partial result. After a limit the app continues by itself once the wait is over. Answers are saved for up to 6 hours, so continuing only asks for what is missing. Live searches are forgotten once a route is finished, so the next check is live again.

Everything specific to Skiplagged is in `core/Skiplagged.kt`, behind the `FareSource` interface.

## Releasing an update

One-time setup:

1. Run `setup-signing.ps1` and back up the folder it creates. Losing that key means uninstalling the app to update it.
2. On GitHub: Settings, Secrets and variables, Actions. Add `KEYSTORE_BASE64` and `KEYSTORE_PASSWORD` from the matching .txt files.
3. On the phone: in Obtainium, tap Add App and paste the repository URL.

Every update after that: commit, push, then push a version tag.

    git tag v1.0.1
    git push origin v1.0.1

GitHub Actions tests, builds, signs and publishes the APK. Obtainium offers it as an update, and app data is kept.

## Development

    ./gradlew testDebugUnitTest   # deal logic, and reading recorded Skiplagged answers
    ./gradlew assembleTrial       # "Paper Plane (test)", as fast as the release and installs next to it
