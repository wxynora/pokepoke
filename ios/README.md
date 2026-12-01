# pokepoke for iOS (SwiftUI) · 0.1.1

The iOS package now follows the Android protocol and interaction model:

- **PokepokeKit** – platform-neutral touch/region/heatmap logic, kiss detection, chat payloads, offline demo,
  OpenAI-compatible streaming, custom-backend v1 (`/events`, job SSE/long-polling and proactive `/stream`) and the
  MCP bridge client (`/app/events`, `/app/stream`, ordered receipts and reconnect status).
- **PokepokeUI** – warm pink-gold frosted-glass SwiftUI touch page. It includes four connection modes, persisted chat,
  MCP status/copy/wake actions, multi-photo management, crop-and-save, painted regions, heatmap, jelly mesh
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

The generated project is iOS 16+, version `0.1.1` / build `2`. Sign it with your own Apple ID to run it on a device.
The app target links the local `PokepokeUI` package product.

## Protocol notes

- **OpenAI compatible:** requests `POST {base}/chat/completions` with the Android-compatible `messages` body. Both
  SSE and ordinary JSON replies are accepted. Only textual `delta.content` / `message.content` is emitted;
  `reasoning_content`, null, role, tool values and finish metadata are ignored. Connect timeout is 20 seconds and
  streaming resource timeout is 120 seconds.
- **Custom backend:** requests `POST {base}/events` with protocol v1, request/session IDs, names, the ready-made
  `message`, optional typed `text`, structured `touches` and ordered `items`. It accepts direct JSON, direct SSE,
  or `{job_id}` followed by `events/stream?after_seq=` with long-poll fallback. Heartbeat comments are kept alive,
  seq gaps are buffered, and failed submissions retry idempotently. The Settings test prints each stage in plain Chinese.
- **MCP bridge:** sends `app/events`, can resend an expired seq, and follows `app/stream?after=`. Replies, expired
  receipts and delivered receipts are delivered in monotonically increasing event-id order. The status light is green
  (`LISTENING`), yellow (`RECONNECTING`), grey (`IDLE`) or dark grey (`OFFLINE`); a transient SSE EOF stays out of
  grey for the current 60-second grace period. The stream read timeout is 45 seconds.

## Local verification without Xcode

The Mac in the development environment has Swift 6.3.3 Command Line Tools but no iOS SDK/Xcode. The pure package
still has a macOS target and is checked with:

```bash
cd ios
swift build
swift test
```

On this Command Line Tools image neither XCTest nor the Swift Testing runtime is installed. `Sources/Testing` is a
small SwiftPM-only entry-point shim that runs protocol smoke checks so `swift test` remains executable and green;
Xcode/iOS projects do not link that internal helper product. UIKit/SwiftUI files are guarded with
`#if canImport(UIKit)` where needed and are intended for iOS 16+ Xcode type-checking.

## Platform note

iOS has no public ambient-light API, so kiss detection uses contact shape (two lip contacts moving against one
another or a short aligned cluster). The visual kiss mark and haptics still work without an ambient-light sensor.
The audio samples are processed as package resources and loaded only through `Bundle.module`; silent mode, missing
routes and simulator audio failures are safely ignored.
