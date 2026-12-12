import { AbilityConstant, bundleManager, ConfigurationConstant, UIAbility, Want } from '@kit.AbilityKit';
import { BusinessError, pasteboard } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { window } from '@kit.ArkUI';
import { registerHttpExecutor } from '../net/HttpBridge';
import dengying from 'libentry.so';

const DOMAIN = 0x0000;

export default class EntryAbility extends UIAbility {
  onCreate(want: Want, launchParam: AbilityConstant.LaunchParam): void {
    this.context.getApplicationContext().setColorMode(ConfigurationConstant.ColorMode.COLOR_MODE_NOT_SET);
    registerHttpExecutor();
    const code = dengying.appInit(this.context.filesDir);
    AppStorage.setOrCreate<boolean>('dy_app_init_ok', code === 1);
    AppStorage.setOrCreate<string>('dy_files_dir', this.context.filesDir);
    hilog.info(DOMAIN, 'DengYing', 'appInit code=%{public}d dir=%{public}s', code, this.context.filesDir);
    try {
      const info = bundleManager.getBundleInfoForSelfSync(bundleManager.BundleFlag.GET_BUNDLE_INFO_WITH_APPLICATION);
      const isDebug = info.appInfo.debug ? 1 : 0;
      dengying.setAppVersion(info.versionName, info.versionCode, isDebug);
      hilog.info(DOMAIN, 'DengYing', 'version=%{public}s code=%{public}d debug=%{public}d', info.versionName, info.versionCode, isDebug);
    } catch (e) {
      const err = e as BusinessError;
      hilog.warn(DOMAIN, 'DengYing', 'setAppVersion failed: code=%{public}d msg=%{public}s', err.code, err.message);
    }
    hilog.info(DOMAIN, 'DengYing', '%{public}s', 'Ability onCreate');
  }

  onDestroy(): void {
    hilog.info(DOMAIN, 'DengYing', '%{public}s', 'Ability onDestroy');
  }

  onWindowStageCreate(windowStage: window.WindowStage): void {
    hilog.info(DOMAIN, 'DengYing', '%{public}s', 'Ability onWindowStageCreate');

    try {
      const mainWindow = windowStage.getMainWindowSync();
      mainWindow.setWindowLayoutFullScreen(true);
      const props: window.WindowProperties = mainWindow.getWindowProperties();
      const w: number = props.windowRect.width;
      const h: number = props.windowRect.height;
      const isLandscape = w > h;
      dengying.setLandscape(isLandscape ? 1 : 0);
      mainWindow.on('windowSizeChange', (size: window.Size) => {
        dengying.setLandscape(size.width > size.height ? 1 : 0);
      });
      dengying.registerOrientationSink((landscape: number): void => {
        try {
          const toLandscape = landscape === 1;
          hilog.info(DOMAIN, 'DengYing', 'orientation sink landscape=%{public}d', landscape);
          mainWindow.setPreferredOrientation(
            toLandscape ? window.Orientation.LANDSCAPE : window.Orientation.PORTRAIT)
            .catch((e: BusinessError) => {
              hilog.warn(DOMAIN, 'DengYing', 'setPreferredOrientation failed: %{public}s', JSON.stringify(e));
            });
          mainWindow.setWindowSystemBarEnable(toLandscape ? [] : ['status', 'navigation'])
            .catch((e: BusinessError) => {
              hilog.warn(DOMAIN, 'DengYing', 'setWindowSystemBarEnable failed: %{public}s', JSON.stringify(e));
            });
        } catch (e) {
          hilog.warn(DOMAIN, 'DengYing', 'orientation sink failed: %{public}s', JSON.stringify(e));
        }
      });
      dengying.registerShellSink((op: number, arg: string): void => {
        try {
          hilog.info(DOMAIN, 'DengYing', 'shell sink op=%{public}d', op);
          if (op === 1) {
            this.context.openLink(arg).catch((e: BusinessError) => {
              hilog.warn(DOMAIN, 'DengYing', 'openLink failed: %{public}s', JSON.stringify(e));
            });
          } else if (op === 2) {
            const data = pasteboard.createData(pasteboard.MIMETYPE_TEXT_PLAIN, arg);
            pasteboard.getSystemPasteboard().setData(data).catch((e: BusinessError) => {
              hilog.warn(DOMAIN, 'DengYing', 'copyText failed: %{public}s', JSON.stringify(e));
            });
          } else if (op === 3) {
            mainWindow.setWindowBrightness(Number.parseFloat(arg)).catch((e: BusinessError) => {
              hilog.warn(DOMAIN, 'DengYing', 'setWindowBrightness failed: %{public}s', JSON.stringify(e));
            });
          } else if (op === 4) {
            mainWindow.setWindowBrightness(-1).catch((e: BusinessError) => {
              hilog.warn(DOMAIN, 'DengYing', 'restore brightness failed: %{public}s', JSON.stringify(e));
            });
          } else if (op === 5) {
            mainWindow.setWindowKeepScreenOn(true).catch((e: BusinessError) => {
              hilog.warn(DOMAIN, 'DengYing', 'keep screen on failed: %{public}s', JSON.stringify(e));
            });
          } else if (op === 6) {
            mainWindow.setWindowKeepScreenOn(false).catch((e: BusinessError) => {
              hilog.warn(DOMAIN, 'DengYing', 'restore screen on failed: %{public}s', JSON.stringify(e));
            });
          }
        } catch (e) {
          hilog.warn(DOMAIN, 'DengYing', 'shell sink failed: %{public}s', JSON.stringify(e));
        }
      });
      try {
        const brightness: number = props.brightness;
        dengying.setScreenInfo(brightness >= 0 ? brightness : -1);
      } catch (e) {
        hilog.warn(DOMAIN, 'DengYing', 'push screen info failed: %{public}s', JSON.stringify(e));
      }
    } catch (e) {
      hilog.warn(DOMAIN, 'DengYing', 'setWindowLayoutFullScreen / orientation failed: %{public}s', JSON.stringify(e));
    }

    windowStage.loadContent('pages/ComposePage', (err) => {
      if (err.code) {
        hilog.error(DOMAIN, 'DengYing', 'Failed to load the content. Cause: %{public}s', JSON.stringify(err));
        return;
      }
      hilog.info(DOMAIN, 'DengYing', 'Succeeded in loading the content.');
    });
  }

  onWindowStageDestroy(): void {
    hilog.info(DOMAIN, 'DengYing', '%{public}s', 'Ability onWindowStageDestroy');
  }

  onForeground(): void {
    hilog.info(DOMAIN, 'DengYing', '%{public}s', 'Ability onForeground');
  }

  onBackground(): void {
    hilog.info(DOMAIN, 'DengYing', '%{public}s', 'Ability onBackground');
  }

  /**
   * 处理系统返回键事件，委托 Kotlin 侧 `OhosBackStack` 按 LIFO 顺序消费。
   *
   * @return `true` 表示事件已消费（如页面出栈或退出全屏），`false` 表示处于根页并交由系统默认退至后台。
   */
  onBackPressed(): boolean {
    const handled: number = dengying.dispatchBack();
    hilog.info(DOMAIN, 'DengYing', 'onBackPressed handled=%{public}d', handled);
    return handled === 1;
  }
}
