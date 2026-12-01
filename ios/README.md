# pokepoke for iOS (SwiftUI)

Two Swift packages in one:

- **PokepokeKit** – pure logic, no UIKit: touch gestures and their wording, kiss detection, painted regions,
  heatmap, chat payloads (`TurnPayload`), the offline demo and the three connections: OpenAI-compatible, custom
  backend (`docs/custom-backend.md`) and the MCP bridge client (`mcp-bridge/`). Same protocols as Android.
- **PokepokeUI** – the SwiftUI touch page (`PokepokeView()`), built on PokepokeKit.

## Add to your own app

Xcode → File → Add Package Dependencies → this repository, then:

```swift
import PokepokeUI

struct ContentView: View {
    var body: some View { PokepokeView() }
}
```

Use only `PokepokeKit` if you want your own UI.

## Demo app

`App/` holds a tiny demo app. Generate its Xcode project with [XcodeGen](https://github.com/yonaskolb/XcodeGen):

```bash
cd ios/App && xcodegen && open PokepokeDemo.xcodeproj
```

Sign it with your own Apple ID to run on a device. CI builds it unsigned on every push.

## Notes

- iOS has no public ambient-light API, so kiss detection relies on contact shape (two lip contacts 12–22 mm apart
  that move against each other, or three in a short line). Expect it to be less reliable than on Android.
- Custom backend and MCP bridge use the same protocols and the same `mcp-bridge/` server as Android; tokens and the
  API key live in the Keychain. The demo app allows plain http so a LAN / Tailscale address works.
