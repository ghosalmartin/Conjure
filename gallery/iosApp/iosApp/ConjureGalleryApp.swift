import SwiftUI
import UIKit
import Shared

/// Hosts the shared Compose app; everything on screen comes from the Kotlin side. Links, from the conjure:// scheme or
/// universal links, and notifications are handed to Conjure, which opens them once navigation is ready.
@main
struct ConjureGalleryApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var delegate

    var body: some Scene {
        WindowGroup {
            ComposeView()
                .ignoresSafeArea()
                .onOpenURL { url in MainViewControllerKt.openLink(url: url.absoluteString) }
                .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
                    if let url = activity.webpageURL { MainViewControllerKt.openLink(url: url.absoluteString) }
                }
        }
    }
}

/// The app delegate, for what SwiftUI doesn't give: notifications from launch, and the APNs token.
final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        MainViewControllerKt.installNotifications()
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        MainViewControllerKt.registeredForPush(deviceToken: deviceToken)
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        MainViewControllerKt.failedToRegisterForPush(error: error)
    }

    func application(_ application: UIApplication, didReceiveRemoteNotification userInfo: [AnyHashable: Any]) async -> UIBackgroundFetchResult {
        // Messages with an alert arrive through the notification centre's delegate; this is for silent ones.
        let aps = userInfo["aps"] as? [String: Any]
        if aps?["alert"] == nil { MainViewControllerKt.receivedPush(userInfo: userInfo) }
        return .noData
    }
}

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
