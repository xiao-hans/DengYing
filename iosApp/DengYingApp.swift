import SwiftUI
import UIKit
import DengYing

/// 将 Compose 方向请求映射为 UIKit `supportedInterfaceOrientations`。
final class OrientationHostingController: UIViewController {

    private let content: UIViewController

    init(content: UIViewController) {
        self.content = content
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) is unused: this controller is built in code")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        addChild(content)
        content.view.frame = view.bounds
        content.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(content.view)
        content.didMove(toParent: self)
    }

    /// 当前允许的界面方向掩码（同步自 `DengYing.IosOrientationLock`）。
    override var supportedInterfaceOrientations: UIInterfaceOrientationMask {
        UIInterfaceOrientationMask(rawValue: UInt(DengYing.IosOrientationLock.shared.mask))
    }

    /// 横屏或全屏播放时隐藏状态栏，竖屏保留。
    override var prefersStatusBarHidden: Bool {
        let mask = UInt(DengYing.IosOrientationLock.shared.mask)
        return mask & UInt(UIInterfaceOrientationMask.landscapeLeft.rawValue) != 0 ||
            mask & UInt(UIInterfaceOrientationMask.landscapeRight.rawValue) != 0
    }

    override var preferredStatusBarUpdateAnimation: UIStatusBarAnimation { .fade }
}

/// 将 Compose `UIViewController` 桥接到 SwiftUI 视图树。
struct ComposeView: UIViewControllerRepresentable {

    func makeUIViewController(context: Context) -> UIViewController {
        let compose = MainViewControllerKt.MainViewController()
        return OrientationHostingController(content: compose)
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

@main
struct DengYingApp: App {
    var body: some Scene {
        WindowGroup {
            ComposeView()
                .ignoresSafeArea(.all)
        }
    }
}
