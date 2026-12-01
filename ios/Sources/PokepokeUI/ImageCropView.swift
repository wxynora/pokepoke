#if canImport(UIKit)
import SwiftUI
import UIKit

/// Full-screen crop: drag to move, pinch to zoom. The saved bitmap has the same cover ratio as the touch stage.
struct ImageCropView: View {
    let image: UIImage
    let onCancel: () -> Void
    let onConfirm: (Data) -> Void
    @State private var zoom: CGFloat = 1
    @State private var offset: CGSize = .zero
    @State private var baseOffset: CGSize = .zero
    @State private var baseZoom: CGFloat = 1
    @State private var saving = false

    var body: some View {
        GeometryReader { geometry in
            let size = geometry.size
            ZStack {
                Color.black.ignoresSafeArea()
                Image(uiImage: image)
                    .resizable().scaledToFill()
                    .frame(width: size.width, height: size.height)
                    .scaleEffect(zoom)
                    .offset(offset)
                    .clipped()
                    .gesture(dragGesture.simultaneously(with: magnifyGesture))
                Rectangle().stroke(Glass.accent.opacity(0.72), lineWidth: 1)
                    .padding(18)
                    .allowsHitTesting(false)
                VStack {
                    HStack {
                        Button("取消", action: onCancel)
                        Spacer()
                        Text("裁剪图片").font(.system(size: 17, design: .serif)).tracking(2)
                        Spacer()
                        Button(saving ? "保存中…" : "使用") { confirm(size: size) }.disabled(saving)
                    }
                    .foregroundStyle(Glass.ink)
                    .padding(.horizontal, 14).padding(.top, 8).padding(.bottom, 11)
                    .background(LinearGradient(colors: [.black.opacity(0.8), .clear], startPoint: .top, endPoint: .bottom))
                    Spacer()
                    Text("拖动调整位置，双指缩放")
                        .font(.system(size: 13, design: .serif)).foregroundStyle(Glass.ink.opacity(0.8))
                        .padding(.bottom, 26)
                }
            }
        }
        .preferredColorScheme(.dark)
    }

    private var dragGesture: some Gesture {
        DragGesture()
            .onChanged { value in offset = CGSize(width: baseOffset.width + value.translation.width, height: baseOffset.height + value.translation.height) }
            .onEnded { _ in baseOffset = offset }
    }

    private var magnifyGesture: some Gesture {
        MagnificationGesture()
            .onChanged { value in zoom = max(1, min(8, baseZoom * value)) }
            .onEnded { _ in baseZoom = zoom }
    }

    private func confirm(size: CGSize) {
        guard let cgImage = image.cgImage, size.width > 0, size.height > 0 else { return }
        saving = true
        let base = max(size.width / CGFloat(cgImage.width), size.height / CGFloat(cgImage.height))
        let effective = base * zoom
        let cropWidth = min(CGFloat(cgImage.width), size.width / effective)
        let cropHeight = min(CGFloat(cgImage.height), size.height / effective)
        let centerX = CGFloat(cgImage.width) / 2 - offset.width / effective
        let centerY = CGFloat(cgImage.height) / 2 - offset.height / effective
        let rect = CGRect(
            x: max(0, min(CGFloat(cgImage.width) - cropWidth, centerX - cropWidth / 2)),
            y: max(0, min(CGFloat(cgImage.height) - cropHeight, centerY - cropHeight / 2)),
            width: cropWidth,
            height: cropHeight
        ).integral
        let cropped = cgImage.cropping(to: rect) ?? cgImage
        let result = UIImage(cgImage: cropped, scale: image.scale, orientation: .up)
        onConfirm(result.jpegData(compressionQuality: 0.94) ?? Data())
        saving = false
    }
}
#endif
