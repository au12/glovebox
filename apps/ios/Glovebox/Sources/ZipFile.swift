import Foundation

/// Puts texts into one zip file. iOS has no call for that, and a debug report is one file.
enum ZipFile {
    /// `deflate` compresses (raw DEFLATE); without it, or when it saves nothing, a file goes in as it is.
    static func make(_ files: [(name: String, data: Data)], at date: Date = Date(), deflate: ((Data) -> Data?)? = nil) -> Data {
        var out = Data(), directory = Data()
        let c = Calendar(identifier: .gregorian).dateComponents([.year, .month, .day, .hour, .minute, .second], from: date)
        let time = UInt16((c.hour ?? 0) << 11 | (c.minute ?? 0) << 5 | (c.second ?? 0) / 2)
        let day = UInt16(max(0, (c.year ?? 1980) - 1980) << 9 | (c.month ?? 1) << 5 | (c.day ?? 1))
        func u16(_ v: UInt16, _ d: inout Data) { d.append(contentsOf: [UInt8(v & 0xFF), UInt8(v >> 8)]) }
        func u32(_ v: UInt32, _ d: inout Data) { d.append(contentsOf: (0..<4).map { UInt8(v >> (8 * UInt32($0)) & 0xFF) }) }
        for f in files {
            let packed = deflate?(f.data).flatMap { $0.count < f.data.count ? $0 : nil }
            let body = packed ?? f.data
            let name = Data(f.name.utf8), offset = UInt32(out.count)
            var head = Data()
            u16(20, &head)          // needs version 2.0
            u16(0x0800, &head)      // the name is UTF-8
            u16(packed == nil ? 0 : 8, &head)
            u16(time, &head)
            u16(day, &head)
            u32(Crc32.of(f.data), &head)
            u32(UInt32(body.count), &head)
            u32(UInt32(f.data.count), &head)
            u16(UInt16(name.count), &head)
            u16(0, &head)
            u32(0x0403_4B50, &out)
            out.append(head)
            out.append(name)
            out.append(body)
            u32(0x0201_4B50, &directory)
            u16(20, &directory)
            directory.append(head)
            u16(0, &directory)      // comment
            u16(0, &directory)      // disk
            u16(1, &directory)      // text
            u32(0, &directory)
            u32(offset, &directory)
            directory.append(name)
        }
        let start = UInt32(out.count)
        out.append(directory)
        u32(0x0605_4B50, &out)
        u16(0, &out)
        u16(0, &out)
        u16(UInt16(files.count), &out)
        u16(UInt16(files.count), &out)
        u32(UInt32(directory.count), &out)
        u32(start, &out)
        u16(0, &out)
        return out
    }
}
