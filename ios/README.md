# pokepoke for iOS (SwiftUI) · 0.1.3

The iOS package now follows the Android protocol and interaction model:

- **PokepokeKit** – platform-neutral touch/region/heatmap logic, kiss detection, chat payloads, offline demo,
  OpenAI-compatible streaming, custom-backend v1 (`/events`, job SSE/long-polling and proactive `/stream`) and the
  MCP bridge client (`/app/events`, `/app/stream`, ordered receipts and reconnect status).
- **PokepokeUI** – warm pink-gold frosted-glass SwiftUI touch page. It includes four connection modes, persisted chat,
  MCP status/copy/wake actions, the character's kiss / touch requests, multi-photo management, crop-and-save, painted regions, heatmap, jelly mesh
  deformation, fading multiply-blended red marks, kiss/feather particles, haptics and optional feather/whip samples.

## Add to your own app

Xcode → File → Add Package Dependencies → this repository, then:

```swift
import PokepokeUI

struct ContentView: View {
    var body: some View { PokepokeView() }
}
```

Use only `PokepokeKit` if you want your own UI. `PokepokeSettings` is Codable and accepts the old preview keys and
connection names (`WEBHOOK`/`MCP`); API keys and pairing tokens are kept in the iOS Keychain by the demo model.

## Demo app

`App/` holds a tiny demo app. Generate its Xcode project with XcodeGen:

```bash
cd ios/App && xcodegen && open PokepokeDemo.xcodeproj
```

The generated project is iOS 17+, version `0.1.3` / build `3`. Sign it with your own Apple ID to run it on a device.
The app target links the local `PokepokeUI` package product.

Every CI run also uploads an unsigned `pokepoke-unsigned.ipa` (artifact `pokepoke-ios-unsigned` on the Actions run page). Pushing a `v*` tag also attaches it to that tag's GitHub Release as `pokepoke-<tag>-ios-unsigned.ipa`; to add it to an existing release, run the iOS workflow manually on `main` with `release_tag` set. It is not signed: re-sign it yourself (Sideloadly, AltStore, TrollStore, or `codesign` with your own certificate) before installing.

## Protocol notes

- **OpenAI compatible:** requests `POST {base}/chat/completions` with the Android-compatible `messages` body. Both
  SSE and ordinary JSON replies are accepted. Only textual `delta.content` / `message.content` is emitted;
  `reasoning_content`, null, role, tool values and finish metadata are ignored. Streams are read byte by byte so
  the blank lines that end SSE events are kept (`AsyncBytes.lines` drops them). A stream fails after 60 seconds
  without a byte and is capped at 10 minutes.
- **Custom backend:** requests `POST {base}/events` with protocol v1, request/session IDs, names, the ready-made
  `message`, optional typed `text`, structured `touches` and ordered `items`. It accepts direct JSON, direct SSE,
  or `{job_id}` followed by `events/stream?after_seq=` with long-poll fallback. Heartbeat comments are kept alive,
  seq gaps are buffered, and failed submissions retry idempotently. The Settings test prints each stage in plain Chinese.
  Every submission carries the painted `regions` and, when it answers a request, `fulfills_request_id`.
- **MCP bridge:** sends `app/events`, can resend an expired seq, and follows `app/stream?after=`. Replies, expired
  receipts and delivered receipts are delivered in monotonically increasing event-id order. The status light is green
  (`LISTENING`), yellow (`RECONNECTING`), grey (`IDLE`) or dark grey (`OFFLINE`); a transient SSE EOF stays out of
  grey for the current 60-second grace period. The stream fails after 45 seconds without a byte and reconnects.
- **Kiss / touch requests:** the character asks through the bridge's `poke_request_touch` (`touch_request` notice), a
  custom-backend `touch_request` event, or an OpenAI-compatible reply line `【请求】亲亲|部位|话`. The touch page shows
  the request; while it is open each touch is checked at once (hand or pinch only; a kiss must land on the region),
  the matching one is sent on its own and a wrong one shows the retry line. Same model as Android
  (`PokepokeKit/TouchRequest.swift` ↔ `core/TouchRequest.kt`).

## Local verification without Xcode

The Mac in the development environment has Swift 6.3.3 Command Line Tools but no iOS SDK/Xcode. The pure package
still has a macOS target and is checked with:

```bash
cd ios
swift build
```

`swift test` (XCTest) needs Xcode; on a Command Line Tools-only Mac it cannot run, so the tests run in GitHub CI.
UIKit/SwiftUI files are guarded with `#if canImport(UIKit)` and are type-checked for iOS 17+ in CI.

## Platform note

iOS has no public ambient-light API, so kiss detection uses contact shape (two lip contacts moving against one
another or a short aligned cluster). The visual kiss mark and haptics still work without an ambient-light sensor.
The audio samples are processed as package resources and loaded only through `Bundle.module`; silent mode, missing
routes and simulator audio failures are safely ignored.
