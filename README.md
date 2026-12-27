# Paper Plane

A personal Android app that watches flight prices from a home airport to a few destinations and sends a notification when a fare drops far below its usual price. Everything runs on the phone.

## How it finds deals

1. Quick prices for every day in the travel window come from Skiplagged's calendar (one request per 60 days).
2. For each travel date, the usual price is the middle price for dates within 15 days of it, seen in checks from the last 45 days. On the first day it uses that day's prices.
3. A fare far enough below that, or under your own price for the route, is confirmed with a live search before it counts.
4. A route alerts once a week per travel month, unless the price drops another 5%.

Your own usual price for a route, set under DETAILS, replaces the one from step 2. One way and return have separate ones.

For a return with a range of nights, the quick prices and the usual price are for the middle of the range. The app then compares every stay in the range for the best departure dates.

The Google button searches Google Flights for the same trip. A one-way hidden-city ticket is searched to its real last stop, because that is the ticket being sold. Round trips made of separate tickets may cost more there.

With "hidden-city off" or a stop limit, the quick prices don't apply because they include every kind of flight. The app then searches a few of the cheapest dates live, and learns the usual price over 5 days of checks.

## Fare source

Prices come from Skiplagged's public server for assistants, https://skiplagged.github.io/mcp/. It is free, needs no key, and limits requests. The app stays at 8 requests a minute or fewer, and stops when asked to wait. Everything specific to Skiplagged is in `core/Skiplagged.kt`, behind the `FareSource` interface.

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
