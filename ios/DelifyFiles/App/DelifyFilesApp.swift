import SwiftUI

@main
struct DelifyFilesApp: App {
    @State private var store = ConnectionStore()
    @State private var account = AccountStore()

    var body: some Scene {
        WindowGroup {
            RootView(store: store, account: account)
                .preferredColorScheme(.dark)
                .tint(AppTheme.primary)
        }
    }
}

struct RootView: View {
    let store: ConnectionStore
    let account: AccountStore
    @State private var selectedTab: Int
    private let autoOpenPicker: Bool

    init(store: ConnectionStore, account: AccountStore) {
        self.store = store
        self.account = account
        #if DEBUG
        let arguments = ProcessInfo.processInfo.arguments
        let storages = arguments.contains("-delify-start-storages")
            || arguments.contains("-delify-show-picker")
        let accountTab = arguments.contains("-delify-start-account")
        self.autoOpenPicker = arguments.contains("-delify-show-picker")
        _selectedTab = State(initialValue: accountTab ? 2 : (storages ? 1 : 0))
        #else
        self.autoOpenPicker = false
        _selectedTab = State(initialValue: 0)
        #endif
    }

    var body: some View {
        TabView(selection: $selectedTab) {
            FilesTab()
                .tag(0)
                .tabItem {
                    Label("Tệp", systemImage: "folder.fill")
                }
            StoragesView(store: store, autoOpenAddFlow: autoOpenPicker)
                .tag(1)
                .tabItem {
                    Label("Máy chủ", systemImage: "externaldrive.fill")
                }
            AccountView(account: account)
                .tag(2)
                .tabItem {
                    Label("Tài khoản", systemImage: "person.crop.circle.fill")
                }
        }
        .toolbarBackground(AppTheme.background, for: .tabBar)
        .toolbarBackground(.visible, for: .tabBar)
        .background(AppTheme.background.ignoresSafeArea())
    }
}
