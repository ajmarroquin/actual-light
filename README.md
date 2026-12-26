# Actual Light

A small [Actual Budget](https://actualbudget.org) tool for the Light Phone III. It shows the
Balance of up to 10 favorite categories and adds a transaction in a few taps. That's all: no
reports, no schedules, no account balances.

It talks straight to your Actual sync server (a home server over Tailscale, PikaPods, or anywhere
else). There's no extra server in between.

## What it does

- **Home:** your favorite categories with this month's Balance, the same number as the Balance
  column on Actual's budget sheet, carryover included.
- **Add:** amount pad (spending by default), category, payee (the ones you use most there, a new
  one, or none), then a review screen with the account you use most from this phone and today's
  date. Save, and it shows the category's new balance.
- **Offline:** the phone keeps its own copy of the budget. A transaction counts right away and is
  sent to your server straight away. If that fails, the phone tries again after 30 seconds and
  waits longer each time, and whenever you open the app. Sending again never makes a duplicate.
- **Light on the battery:** it syncs when you open it and once a night, around 4am. If your server
  is slow to answer, you see the saved balances and how old they are, and they update when it does.
- **End-to-end encryption:** supported. You type the encryption password once on the phone; only
  the key made from it is kept, locked by the phone's Android Keystore. The sign-in token is kept
  the same way. Passwords themselves are never stored.
- **Envelope budgets.** Tracking budgets aren't supported yet.

## Install

1. Download `actual-light.apk` from the latest [release](../../releases) (or from a build's
   artifacts under Actions).
2. On the phone, turn on Developer mode and open the Tool Manager.
3. Under Developer Keys, add the SHA-256 signing key shown in the release notes, if it isn't
   there yet.
4. Upload `actual-light.apk`.

Then open Actual Light, tap **SET UP**, enter your server's address, and sign in with either an
API key from Actual or your server password. Pick a budget, enter its encryption password if it
has one, and star up to 10 categories.

## Signing

Builds are signed with the key in the `LIGHT_SIGNING_KEYSTORE` Actions secret (a base64 keystore
with alias `androiddebugkey` and password `android`, the same setup as Tailscale Light), so updates
install over earlier versions. Without that secret, builds use the Light SDK's public dev key.

## Checking the numbers against your own budget

`check-balances.jar` (a build artifact) downloads your budget read-only and prints every
category's Balance for a month, so you can compare it with Actual's budget sheet. It changes
nothing in your budget.

```
java -jar check-balances.jar --server https://your-server --budget "My Budget" --month 2026-12
```

It asks for your server password (or set `ACTUAL_API_KEY`) and, for an encrypted budget, the
encryption password, without showing what you type.

## How it's built

- `tool/` is the Light SDK tool. CI copies it into a checkout of
  [lightphone/light-sdk](https://github.com/lightphone/light-sdk) and builds the APK there.
- `tool/src/main/kotlin/com/ajmarroquin/actuallight/core/` is Actual's sync protocol (protobuf,
  CRDT messages, merkle trie, encryption) and the budget math, in plain Kotlin.
- `jvm/` builds that same core code for the desktop, for tests and `check-balances`.
- `test-server/` seeds a local Actual sync server with an encrypted test budget. CI checks the
  phone's balances against Actual's own numbers to the cent, adds a transaction from the phone
  side, and confirms Actual sees it with nothing duplicated.

Not affiliated with Actual Budget or Light.
