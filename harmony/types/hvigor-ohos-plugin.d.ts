/**
 * 为 `hvigorfile.ts` 引用的 `@ohos/hvigor-ohos-plugin` 提供最小类型声明，供静态类型检查使用。
 *
 * 该模块由 DevEco 构建工具链在构建期解析，本声明仅导出 `appTasks` 与 `hapTasks`，不参与实际 hvigor 构建或运行时。
 */
declare module '@ohos/hvigor-ohos-plugin' {
  export const appTasks: unknown;
  export const hapTasks: unknown;
}
