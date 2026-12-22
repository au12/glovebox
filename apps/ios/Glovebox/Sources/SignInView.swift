import SwiftUI

/// Signing in: with a user name and password (or none, on a server without sign-in), the code from
/// "Link a phone", or an API key. The phone gets a token of its own, listed under Admin > Phones & keys on the web.
struct SignInView: View {
    var prefilled: Links.Link?
    @State private var server = ""
    @State private var username = ""
    @State private var password = ""
    @State private var key = ""
    @State private var mode = 0
    @State private var busy = false
    @State private var error: String?
    @State private var scanning = false

    /// Signs in with a link code (from the camera or a tapped link).
    @MainActor static func use(_ l: Links.Link) {
        let s = AppSettings.shared
        s.server = l.server
        s.accountName = ""
        s.token = l.token
        Task { await AppModel.shared.sync(force: true) }
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        BrandMark().frame(width: 96, height: 70)
                        Text("Glovebox").font(.display(38, relativeTo: .largeTitle))
                        Text("Your cars, what's due and your documents, on the phone and offline.").font(.gbBody).foregroundStyle(GB.text2)
                    }
                    .listRowBackground(Color.clear)
                }
                Section {
                    Button { scanning = true } label: { Label("Scan a sign-in code", systemImage: "qrcode.viewfinder") }
                } footer: {
                    Text("A sign-in code comes from Glovebox on the web: Phones & keys › Link a phone (under Admin, or in your account menu). Whoever runs your Glovebox can also make one for you. Works with any sign-in, OpenID included.")
                }
                Section {
                    TextField("Server, like glovebox.example.com", text: $server)
                        .textContentType(.URL).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    Picker("With", selection: $mode) {
                        Text("Password").tag(0)
                        Text("API key").tag(1)
                    }
                    .pickerStyle(.segmented)
                    if mode == 0 {
                        TextField("User name", text: $username).textContentType(.username).textInputAutocapitalization(.never).autocorrectionDisabled()
                        SecureField("Password", text: $password).textContentType(.password)
                    } else {
                        SecureField("API key", text: $key)
                    }
                    Button(action: signIn) {
                        HStack { Text("Sign in"); if busy { Spacer(); ProgressView() } }
                    }
                    .disabled(busy || server.isEmpty || (mode == 1 && key.isEmpty))
                } header: {
                    Text("Or sign in")
                } footer: {
                    Text(mode == 0 ? "The same name and password you use on the web. On a server without sign-in, leave them empty."
                         : "A key that can edit, from Phones & keys › Make a key on the web.")
                }
                Section {
                    NavigationLink { DongleTestView() } label: { Label("Test an OBD dongle", systemImage: "testtube.2") }
                } footer: {
                    Text("Needs no account: see what a dongle can do, and send it in to get it supported.")
                }
                if let error {
                    Section { Text(error).foregroundStyle(.red) }
                }
            }
            .sheet(isPresented: $scanning) {
                QRScannerView { text in
                    scanning = false
                    if let l = Links.parse(text) { Self.use(l) } else { error = "That isn't a Glovebox link code." }
                }
                .ignoresSafeArea()
            }
            .onAppear { if let prefilled { Self.use(prefilled) } }
        }
    }

    private func signIn() {
        busy = true
        error = nil
        Task {
            defer { busy = false }
            let base = Links.normalise(server)
            if mode == 1 {
                let s = AppSettings.shared
                s.server = base
                s.token = key.trimmingCharacters(in: .whitespaces)
                await AppModel.shared.sync(force: true)
                if let e = AppModel.shared.lastError { error = e; s.token = "" }
                return
            }
            do {
                let r = try await GloveboxClient(base: base, token: "").signIn(username: username, password: password)
                let s = AppSettings.shared
                s.server = base
                s.accountName = r.userName
                s.token = r.token
                await AppModel.shared.sync(force: true)
            } catch {
                self.error = error.localizedDescription
            }
        }
    }
}
