import { hilog } from '@kit.PerformanceAnalysisKit';
import { ArkUIViewController, Compose } from 'compose';
import dengying from 'libentry.so';

const DOMAIN = 0x0000;
const TAG = 'DY/Compose';

@Entry
@Component
struct ComposePage {
  private controller: ArkUIViewController | undefined = undefined;
  @StorageLink('dy_app_init_ok') appInitOk: boolean = false;
  @StorageProp('dy_files_dir') filesDir: string = '';
  @State controllerReady: boolean = false;
  @State errorMessage: string = '';
  private surfaceController: XComponentController = new XComponentController();
  private surfaceId: string = '';

  private initController(): void {
    if (!this.appInitOk) {
      this.controller = undefined;
      this.controllerReady = false;
      this.errorMessage = '应用核心模块初始化失败，请重试';
      hilog.error(DOMAIN, TAG, '%{public}s', 'skip MainArkUIViewController: appInit failed');
      return;
    }
    try {
      this.controller = dengying.MainArkUIViewController();
      this.controllerReady = this.controller !== undefined;
      this.errorMessage = this.controllerReady ? '' : '渲染控制器创建失败，请重试';
      hilog.warn(DOMAIN, TAG, 'controller created %{public}s',
        this.controllerReady ? 'ok' : 'null');
    } catch (e) {
      this.controller = undefined;
      this.controllerReady = false;
      this.errorMessage = JSON.stringify(e);
      hilog.error(DOMAIN, TAG, 'controller create failed: %{public}s', this.errorMessage);
    }
  }

  private retryInit(): void {
    try {
      const code = dengying.appInit(this.filesDir);
      this.appInitOk = code === 1;
      hilog.warn(DOMAIN, TAG, 'retry appInit code=%{public}d', code);
    } catch (e) {
      this.appInitOk = false;
      this.errorMessage = JSON.stringify(e);
      hilog.error(DOMAIN, TAG, 'retry appInit failed: %{public}s', this.errorMessage);
      return;
    }
    this.initController();
  }

  aboutToAppear(): void {
    this.initController();
  }

  build(): void {
    Stack({ alignContent: Alignment.TopStart }) {
      XComponent({
        id: 'dy_video_surface',
        type: XComponentType.SURFACE,
        controller: this.surfaceController
      })
        .onLoad(() => {
          try {
            this.surfaceId = this.surfaceController.getXComponentSurfaceId();
            dengying.setVideoSurfaceId(this.surfaceId);
            hilog.warn(DOMAIN, TAG, 'surface ready: %{public}s', this.surfaceId);
          } catch (e) {
            hilog.error(DOMAIN, TAG, 'surface onLoad failed: %{public}s', JSON.stringify(e));
          }
        })
        .onDestroy(() => {
          try {
            if (this.surfaceId !== '') {
              dengying.clearVideoSurfaceId(this.surfaceId);
            }
          } catch (e) {
            hilog.warn(DOMAIN, TAG, 'surface onDestroy failed: %{public}s', JSON.stringify(e));
          }
          this.surfaceId = '';
        })
        .width('100%')
        .height('100%')

      Column() {
        if (this.appInitOk && this.controllerReady && this.controller !== undefined) {
          Compose({
            pageId: 'Compose_0',
            controller: this.controller,
            libraryName: 'entry',
            onBackPressed: () => {
              try {
                if (this.controller !== undefined && this.controller.onBackPress()) {
                  return true;
                }
              } catch (e) {
                hilog.warn(DOMAIN, TAG, 'onBackPress threw: %{public}s', JSON.stringify(e));
              }
              return dengying.dispatchBack() === 1;
            }
          })
        } else {
          Column({ space: 16 }) {
            Text(this.errorMessage === '' ? '正在初始化…' : this.errorMessage)
              .fontSize(16)
              .fontColor(Color.White)
              .textAlign(TextAlign.Center)
            Button('重试初始化')
              .onClick(() => {
                this.retryInit();
              })
          }
          .width('100%')
          .height('100%')
          .padding(24)
          .justifyContent(FlexAlign.Center)
          .alignItems(HorizontalAlign.Center)
          .backgroundColor('#121212')
        }
      }
      .width('100%')
      .height('100%')
      .backgroundColor(Color.Transparent)
    }
    .width('100%')
    .height('100%')
  }

  onPageShow(): void {
    if (this.controller !== undefined) {
      try {
        this.controller.onPageShow();
      } catch (e) {
        hilog.warn(DOMAIN, TAG, 'onPageShow threw: %{public}s', JSON.stringify(e));
      }
    }
  }

  onPageHide(): void {
    if (this.controller !== undefined) {
      try {
        this.controller.onPageHide();
      } catch (e) {
        hilog.warn(DOMAIN, TAG, 'onPageHide threw: %{public}s', JSON.stringify(e));
      }
    }
  }

  onBackPress(): boolean {
    if (this.controller === undefined) {
      return false;
    }
    try {
      return this.controller.onBackPress();
    } catch (e) {
      hilog.warn(DOMAIN, TAG, 'onBackPress threw: %{public}s', JSON.stringify(e));
      return false;
    }
  }
}
