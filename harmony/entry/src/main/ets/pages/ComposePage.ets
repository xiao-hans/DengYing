import { hilog } from '@kit.PerformanceAnalysisKit';
import { ArkUIViewController, Compose } from 'compose';
import dengying from 'libentry.so';

const DOMAIN = 0x0000;
const TAG = 'DY/Compose';

@Entry
@Component
struct ComposePage {
  private controller: ArkUIViewController | undefined = undefined;
  @State errorMessage: string = '';
  private surfaceController: XComponentController = new XComponentController();
  private surfaceId: string = '';

  aboutToAppear(): void {
    try {
      this.controller = dengying.MainArkUIViewController();
      hilog.warn(DOMAIN, TAG, 'controller created %{public}s',
        this.controller === undefined ? 'null' : 'ok');
    } catch (e) {
      this.errorMessage = JSON.stringify(e);
      hilog.error(DOMAIN, TAG, 'controller create failed: %{public}s', this.errorMessage);
    }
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
        if (this.controller !== undefined) {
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
          Text(this.errorMessage === '' ? 'controller pending' : this.errorMessage)
            .fontSize(16)
            .fontColor(Color.Red)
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
