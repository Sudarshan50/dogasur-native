import SwiftUI

@main
struct DogasurApp: App {
    @StateObject private var container: AppContainer

    init() {
        let container = AppContainer()
        _container = StateObject(wrappedValue: container)
        // Safety reconciliation runs from the app lifecycle, never from view appearance.
        container.bootstrapEngine()
    }

    var body: some Scene {
        WindowGroup {
            RootView(container: container)
                .environmentObject(container)
                .preferredColorScheme(.dark)
                .background(Theme.colors.background)
        }
    }
}
