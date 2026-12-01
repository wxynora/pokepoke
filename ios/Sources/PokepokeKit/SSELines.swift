import Foundation

/// Lines of a byte stream, keeping empty lines.
///
/// `URLSession.AsyncBytes.lines` silently drops empty lines, but server-sent events end at an empty line, so a
/// long-lived stream read through `.lines` would never hand over an event until the connection closed.
public struct RawLines<Base: AsyncSequence>: AsyncSequence where Base.Element == UInt8 {
    public typealias Element = String
    let base: Base

    public struct AsyncIterator: AsyncIteratorProtocol {
        var bytes: Base.AsyncIterator
        var done = false

        public mutating func next() async throws -> String? {
            guard !done else { return nil }
            var line: [UInt8] = []
            while let byte = try await bytes.next() {
                if byte == 0x0A {
                    if line.last == 0x0D { line.removeLast() }
                    return String(decoding: line, as: UTF8.self)
                }
                line.append(byte)
            }
            done = true
            if line.last == 0x0D { line.removeLast() }
            return line.isEmpty ? nil : String(decoding: line, as: UTF8.self)
        }
    }

    public func makeAsyncIterator() -> AsyncIterator { AsyncIterator(bytes: base.makeAsyncIterator()) }
}

extension AsyncSequence where Element == UInt8 {
    /// Every line, including empty ones (see `RawLines`).
    public var rawLines: RawLines<Self> { RawLines(base: self) }
}
