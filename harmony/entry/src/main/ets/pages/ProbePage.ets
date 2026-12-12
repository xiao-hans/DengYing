import { hilog } from '@kit.PerformanceAnalysisKit';
import { UIContext, NodeController, FrameNode, RenderNode, DrawContext } from '@kit.ArkUI';
import { drawing } from '@kit.ArkGraphics2D';

const DOMAIN = 0x0000;
const TAG = 'DY/Probe';

/**
 * 独立于 Compose 与 Kotlin/Native 链路的纯 ArkUI `RenderNode` 绘制探针节点。
 *
 * 仅依赖 ArkUI 原生 `NodeContainer`、`NodeController` 与 `RenderNode` 执行基础绘制并通过 `hilog`（`DY/Probe`）记录绘制次数，用于验证宿主 ArkUI 渲染链路本身是否工作。
 */
class ProbeRenderNode extends RenderNode {
  private drawCount: number = 0;

  draw(context: DrawContext): void {
    this.drawCount++;
    hilog.warn(DOMAIN, TAG, 'RenderNode.draw #%{public}d w=%{public}d h=%{public}d',
      this.drawCount, context.size.width, context.size.height);
    try {
      context.canvas.drawColor(0xFF2244FF, drawing.BlendMode.SRC_OVER);
    } catch (e) {
      hilog.error(DOMAIN, TAG, 'drawColor threw: %{public}s', JSON.stringify(e));
    }
  }
}

class ProbeController extends NodeController {
  private renderNode: ProbeRenderNode | null = null;
  private rootNode: FrameNode | null = null;
  private invalidateCount: number = 0;

  makeNode(uiContext: UIContext): FrameNode | null {
    hilog.warn(DOMAIN, TAG, 'makeNode called');
    this.rootNode = new FrameNode(uiContext);
    const rn = this.rootNode.getRenderNode();
    if (rn === null) {
      hilog.error(DOMAIN, TAG, 'rootNode.getRenderNode() returned null');
      return this.rootNode;
    }
    this.renderNode = new ProbeRenderNode();
    this.renderNode.frame = { x: 0, y: 0, width: 1308, height: 2646 };
    this.renderNode.backgroundColor = 0xFF2244FF;
    rn.appendChild(this.renderNode);
    hilog.warn(DOMAIN, TAG, 'appendChild done, rootRenderNode=%{public}s', String(rn));
    return this.rootNode;
  }

  onResize(size: SizeResult): void {
    hilog.warn(DOMAIN, TAG, 'onResize w=%{public}d h=%{public}d', size.width, size.height);
    if (this.renderNode !== null) {
      this.renderNode.frame = { x: 0, y: 0, width: size.width, height: size.height };
    }
  }

  invalidateProbe(): void {
    this.invalidateCount++;
    if (this.invalidateCount <= 3 || this.invalidateCount % 60 === 0) {
      hilog.warn(DOMAIN, TAG, 'invalidateProbe #%{public}d renderNode=%{public}s',
        this.invalidateCount, this.renderNode === null ? 'null' : 'ok');
    }
    if (this.renderNode !== null) {
      this.renderNode.invalidate();
    }
  }
}

@Entry
@Component
struct ProbePage {
  private controller: ProbeController = new ProbeController();
  private timer: number = -1;

  aboutToAppear(): void {
    hilog.warn(DOMAIN, TAG, 'ProbePage aboutToAppear');
    this.timer = setInterval(() => {
      this.controller.invalidateProbe();
    }, 16);
  }

  aboutToDisappear(): void {
    if (this.timer !== -1) {
      clearInterval(this.timer);
      this.timer = -1;
    }
  }

  build() {
    Column() {
      NodeContainer(this.controller)
        .width('100%')
        .height('100%')
    }
    .width('100%')
    .height('100%')
    .backgroundColor(Color.White)
  }
}
