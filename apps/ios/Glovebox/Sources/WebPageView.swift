import SwiftUI
import WebKit

/// One of Glovebox's web pages inside the app, already signed in.
struct WebPageView: View {
    let page: String
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            WebView(request: GloveboxClient().webRequest(page))
                .ignoresSafeArea(edges: .bottom)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
                .navigationBarTitleDisplayMode(.inline)
        }
    }

    private struct WebView: UIViewRepresentable {
        let request: URLRequest
        func makeUIView(context: Context) -> WKWebView {
            let w = WKWebView()
            w.allowsBackForwardNavigationGestures = true
            w.load(request)
            return w
        }
        func updateUIView(_ w: WKWebView, context: Context) {}
    }
}
