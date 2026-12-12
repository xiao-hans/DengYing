#include <napi/native_api.h>

#include <dlfcn.h>
#include <hilog/log.h>
#include <cstdlib>
#include <memory>
#include <string>

extern "C" void androidx_compose_ui_arkui_init(void* env, void* exports);

#define BRIDGE_LOG(fmt, ...) OH_LOG_Print(LOG_APP, LOG_WARN, 0x0000, "NapiBridge", fmt, ##__VA_ARGS__)

namespace {

void ClearPendingException(napi_env env) {
  napi_value exc = nullptr;
  bool has = false;
  if (napi_is_exception_pending(env, &has) == napi_ok && has) {
    napi_get_and_clear_last_exception(env, &exc);
    BRIDGE_LOG("cleared pending exception at forwarder entry");
  }
}

std::string ReadString(napi_env env, napi_value value) {
  size_t len = 0;
  napi_get_value_string_utf8(env, value, nullptr, 0, &len);
  std::string out(len, '\0');
  if (len > 0) {
    napi_get_value_string_utf8(env, value, out.data(), len + 1, &len);
  }
  return out;
}

napi_value WrapString(napi_env env, const char* text) {
  napi_value result = nullptr;
  napi_create_string_utf8(env, text, NAPI_AUTO_LENGTH, &result);
  return result;
}

using StartHttpTestFn = int32_t (*)(const char*);
using HttpTestRunningFn = int32_t (*)();
using HttpTestResultFn = const char* (*)();

void* DengyingHandle() {
  static void* handle = dlopen("libdengyui.so", RTLD_NOW | RTLD_GLOBAL);
  return handle;
}

template <typename Fn>
Fn ResolveTop(const char* name) {
  return reinterpret_cast<Fn>(dlsym(DengyingHandle(), name));
}

using ComposeViewFn = void* (*)(void*);
using ComposeDispatchTouchFn = int32_t (*)(void*, void*);

void* DengyuiHandle() {
  static void* handle = dlopen("libdengyui.so", RTLD_NOW | RTLD_GLOBAL);
  return handle;
}

template <typename Fn>
Fn ResolveUi(const char* name) {
  return reinterpret_cast<Fn>(dlsym(DengyuiHandle(), name));
}

napi_ref g_controllerRef = nullptr;
napi_ref g_rootNodeRef = nullptr;
bool g_fusionInjected = false;
napi_ref g_nodeCtorRef = nullptr;
napi_ref g_statusCtorRef = nullptr;
double g_pixelRatio = 3.5;

using InitRenderNodeContextFn =
    void (*)(napi_env, napi_value, napi_value, double, bool);
using InitFusionRendererNodeFn =
    void (*)(void*, napi_env, bool, napi_value, napi_value, bool);
using GetJsNodeFn = napi_value (*)(void*);

napi_value InjectFusionRenderer(napi_env env) {
  if (g_fusionInjected || g_nodeCtorRef == nullptr ||
      g_statusCtorRef == nullptr || g_controllerRef == nullptr) {
    return nullptr;
  }
  napi_value nodeCtor = nullptr;
  napi_value statusCtor = nullptr;
  napi_value controller = nullptr;
  napi_get_reference_value(env, g_nodeCtorRef, &nodeCtor);
  napi_get_reference_value(env, g_statusCtorRef, &statusCtor);
  napi_get_reference_value(env, g_controllerRef, &controller);
  if (nodeCtor == nullptr || statusCtor == nullptr || controller == nullptr) {
    BRIDGE_LOG("InjectFusionRenderer: reference value null");
    return nullptr;
  }

  auto initCtx = ResolveUi<InitRenderNodeContextFn>(
      "_ZN8androidx7compose2ui5arkui5utils41ArkUIViewController_initRenderNode"
      "ContextEP10napi_env__P12napi_value__S7_db");
  if (initCtx == nullptr) {
    BRIDGE_LOG("InjectFusionRenderer: initRenderNodeContext symbol missing");
    return nullptr;
  }
  initCtx(env, nodeCtor, statusCtor, g_pixelRatio, false);
  BRIDGE_LOG("InjectFusionRenderer: initRenderNodeContext ok");

  auto initNode = ResolveUi<InitFusionRendererNodeFn>(
      "_ZN8androidx7compose2ui5arkui5utils42ArkUIViewController_initFusion"
      "RendererNodeEPNS3_19ArkUIViewControllerEP10napi_env__bP12napi_value__S9_b");
  if (initNode == nullptr) {
    BRIDGE_LOG("InjectFusionRenderer: initFusionRendererNode symbol missing");
    return nullptr;
  }

  napi_value frameMgr = nullptr;
  napi_value noop = nullptr;
  napi_create_object(env, &frameMgr);
  napi_create_function(env, "postFrameCallback", NAPI_AUTO_LENGTH,
                       [](napi_env, napi_callback_info) -> napi_value {
                         return nullptr;
                       },
                       nullptr, &noop);
  napi_set_named_property(env, frameMgr, "postFrameCallback", noop);
  napi_value rootContent = nullptr;
  if (g_rootNodeRef != nullptr) {
    napi_get_reference_value(env, g_rootNodeRef, &rootContent);
  }
  if (rootContent == nullptr) {
    BRIDGE_LOG("InjectFusionRenderer: rootContent null");
    return nullptr;
  }

  void* controllerPtr = nullptr;
  if (napi_unwrap(env, controller, &controllerPtr) != napi_ok ||
      controllerPtr == nullptr) {
    BRIDGE_LOG("InjectFusionRenderer: napi_unwrap controller failed");
    return nullptr;
  }

  initNode(controllerPtr, env, false, rootContent, frameMgr, false);
  BRIDGE_LOG("InjectFusionRenderer: initFusionRendererNode ok");
  g_fusionInjected = true;

  auto getJsNode = ResolveUi<GetJsNodeFn>(
      "_ZN8androidx7compose2ui5arkui5utils28ArkUiViewControllerGetJsNodeEPNS3_"
      "19ArkUIViewControllerE");
  if (getJsNode == nullptr) {
    BRIDGE_LOG("InjectFusionRenderer: GetJsNode symbol missing");
    return nullptr;
  }
  napi_value jsNode = getJsNode(controllerPtr);
  BRIDGE_LOG("InjectFusionRenderer: jsNode=%{public}p",
             reinterpret_cast<void*>(jsNode));
  return jsNode;
}

napi_value MainArkUIViewController(napi_env env, napi_callback_info) {
  auto make = ResolveUi<ComposeViewFn>("MainArkUIViewController");
  if (make == nullptr) {
    BRIDGE_LOG("MainArkUIViewController: libdengyui missing symbol (%{public}s)",
               dlerror() == nullptr ? "no dlerror" : dlerror());
    napi_value undef = nullptr;
    napi_get_undefined(env, &undef);
    return undef;
  }
  void* controller = make(reinterpret_cast<void*>(env));
  if (controller == nullptr) {
    BRIDGE_LOG("MainArkUIViewController: controller null");
    napi_value undef = nullptr;
    napi_get_undefined(env, &undef);
    return undef;
  }
  BRIDGE_LOG("MainArkUIViewController: controller=%{public}p", controller);
  if (g_controllerRef == nullptr) {
    napi_create_reference(env, reinterpret_cast<napi_value>(controller), 1,
                          &g_controllerRef);
  }
  return reinterpret_cast<napi_value>(controller);
}

using CreateRootNodeFn = void* (*)();
using RenderNodeDrawFn = void (*)(void*, void*, void*);
using RenderNodeNotifyRedrawFn = void (*)(void*, void*);
using NodeCtorFn = void (*)(void*, void*);
using SetPixelRatioFn = void (*)(double);

napi_value NativeCreateRootNode(napi_env env, napi_callback_info) {
  ClearPendingException(env);
  BRIDGE_LOG("nativeCreateRootNode: called");
  auto fn = ResolveUi<CreateRootNodeFn>("createRootRenderNode");
  if (fn == nullptr) {
    BRIDGE_LOG("nativeCreateRootNode: symbol missing (%{public}s)",
               dlerror() == nullptr ? "no dlerror" : dlerror());
    return nullptr;
  }
  void* root = fn();
  if (root == nullptr) {
    BRIDGE_LOG("nativeCreateRootNode: root null");
    return nullptr;
  }
  if (g_rootNodeRef == nullptr) {
    napi_create_reference(env, reinterpret_cast<napi_value>(root), 1,
                          &g_rootNodeRef);
  }
  BRIDGE_LOG("nativeCreateRootNode: root=%{public}p", root);

  constexpr int kFusionInject = 1;
  if (kFusionInject != 0) {
    napi_value jsNode = InjectFusionRenderer(env);
    if (jsNode != nullptr) {
      return jsNode;
    }
  }
  return reinterpret_cast<napi_value>(root);
}

napi_value NativeRenderNodeDraw(napi_env env, napi_callback_info info) {
  ClearPendingException(env);
  size_t argc = 2;
  napi_value argv[2] = {nullptr, nullptr};
  napi_status status = napi_get_cb_info(env, info, &argc, argv, nullptr, nullptr);
  if (status != napi_ok || argc < 2) {
    napi_throw_type_error(env, nullptr, "Expected canvas argument");
    return nullptr;
  }
  BRIDGE_LOG("nativeOHRenderNodeDraw: called");
  auto fn = ResolveUi<RenderNodeDrawFn>("renderNodeDraw");
  if (fn == nullptr) {
    BRIDGE_LOG("nativeOHRenderNodeDraw: symbol missing");
    return nullptr;
  }
  fn(reinterpret_cast<void*>(env), reinterpret_cast<void*>(argv[0]),
     reinterpret_cast<void*>(argv[1]));
  return nullptr;
}

napi_value NativeRenderNodeNotifyRedraw(napi_env env, napi_callback_info info) {
  ClearPendingException(env);
  size_t argc = 1;
  napi_value argv[1] = {nullptr};
  napi_status status = napi_get_cb_info(env, info, &argc, argv, nullptr, nullptr);
  if (status != napi_ok || argc < 1) {
    napi_throw_type_error(env, nullptr, "Expected renderNode argument");
    return nullptr;
  }
  static int s_notifyCount = 0;
  ++s_notifyCount;
  if (s_notifyCount <= 5 || s_notifyCount % 300 == 0) {
    BRIDGE_LOG("nativeOHRenderNotifyRedraw: called n=%{public}d", s_notifyCount);
  }
  auto fn = ResolveUi<RenderNodeNotifyRedrawFn>("renderNodeNotifyRedraw");
  static int s_notifyProbe = 0;
  if (s_notifyProbe < 3 && fn != nullptr) {
    s_notifyProbe++;
    constexpr long kGDoRedrawOffset = 0x1ea2070;
    constexpr long kRedrawPendingOffset = 1153;
    constexpr long kImplPtrOffset = 1504;
    napi_valuetype argType = napi_undefined;
    napi_typeof(env, argv[0], &argType);
    napi_value ptrProp = nullptr;
    napi_valuetype ptrType = napi_undefined;
    void* nodePtr = nullptr;
    if (argType == napi_object &&
        napi_get_named_property(env, argv[0], "OHRenderNodePtr", &ptrProp) ==
            napi_ok) {
      napi_typeof(env, ptrProp, &ptrType);
      if (ptrType == napi_external) {
        napi_get_value_external(env, ptrProp, &nodePtr);
      }
    }
    Dl_info dlInfo{};
    void* gDoRedraw = nullptr;
    const char* soBase = "";
    if (dladdr(reinterpret_cast<void*>(fn), &dlInfo) != 0 &&
        dlInfo.dli_fbase != nullptr) {
      soBase = reinterpret_cast<const char*>(dlInfo.dli_fbase);
      gDoRedraw = *reinterpret_cast<void**>(
          const_cast<char*>(soBase) + kGDoRedrawOffset);
    }
    int pendingFlag = -1;
    int implNonNull = -1;
    if (nodePtr != nullptr) {
      pendingFlag = *reinterpret_cast<int*>(
          reinterpret_cast<char*>(nodePtr) + kRedrawPendingOffset);
      implNonNull = (*reinterpret_cast<void**>(
                         reinterpret_cast<char*>(nodePtr) + kImplPtrOffset) != nullptr)
                        ? 1
                        : 0;
    }
    BRIDGE_LOG(
        "notifyRedraw probe: argType=%{public}d ptrType=%{public}d node=%{public}p "
        "gDoRedraw=%{public}p soBase=%{public}p pending=%{public}d implNonNull=%{public}d",
        static_cast<int>(argType), static_cast<int>(ptrType), nodePtr, gDoRedraw,
        soBase, pendingFlag, implNonNull);
  }
  if (fn == nullptr) {
    BRIDGE_LOG("nativeOHRenderNotifyRedraw: symbol missing");
    return nullptr;
  }
  fn(reinterpret_cast<void*>(env), reinterpret_cast<void*>(argv[0]));
  return nullptr;
}

napi_value NativeRegisterNodeConstructor(napi_env env, napi_callback_info info) {
  ClearPendingException(env);
  size_t argc = 1;
  napi_value argv[1] = {nullptr};
  napi_get_cb_info(env, info, &argc, argv, nullptr, nullptr);
  if (argc < 1) {
    return nullptr;
  }
  if (g_nodeCtorRef == nullptr) {
    napi_create_reference(env, argv[0], 1, &g_nodeCtorRef);
  }
  BRIDGE_LOG("nativeRegisterNodeConstructor: ctor cached ref=%{public}p",
             reinterpret_cast<void*>(g_nodeCtorRef));
  auto fn = ResolveUi<NodeCtorFn>("setNodeConstructor");
  if (fn == nullptr) {
    BRIDGE_LOG("nativeRegisterNodeConstructor: symbol missing");
    return nullptr;
  }
  fn(reinterpret_cast<void*>(env), reinterpret_cast<void*>(argv[0]));
  return nullptr;
}

napi_value NativeRegisterNodeStatusModifyConstructor(napi_env env,
                                                      napi_callback_info info) {
  ClearPendingException(env);
  size_t argc = 1;
  napi_value argv[1] = {nullptr};
  napi_get_cb_info(env, info, &argc, argv, nullptr, nullptr);
  if (argc < 1) {
    return nullptr;
  }
  if (g_statusCtorRef == nullptr) {
    napi_create_reference(env, argv[0], 1, &g_statusCtorRef);
  }
  BRIDGE_LOG(
      "nativeRegisterNodeStatusModifyConstructor: statusCtor cached ref=%{public}p",
      reinterpret_cast<void*>(g_statusCtorRef));
  auto fn = ResolveUi<NodeCtorFn>("buildInstance");
  if (fn == nullptr) {
    BRIDGE_LOG("nativeRegisterNodeStatusModifyConstructor: symbol missing");
    return nullptr;
  }
  fn(reinterpret_cast<void*>(env), reinterpret_cast<void*>(argv[0]));
  return nullptr;
}

napi_value NativeSetPixelRatio(napi_env env, napi_callback_info info) {
  ClearPendingException(env);
  size_t argc = 1;
  napi_value argv[1] = {nullptr};
  napi_get_cb_info(env, info, &argc, argv, nullptr, nullptr);
  double ratio = 1.0;
  if (argc >= 1) {
    napi_get_value_double(env, argv[0], &ratio);
  }
  g_pixelRatio = ratio;
  BRIDGE_LOG("nativeSetPixelRatio: ratio=%{public}f", ratio);
  auto fn = ResolveUi<SetPixelRatioFn>("setPixelRatio");
  if (fn == nullptr) {
    BRIDGE_LOG("nativeSetPixelRatio: symbol missing");
    return nullptr;
  }
  fn(ratio);
  return nullptr;
}

napi_value StartHttpTest(napi_env env, napi_callback_info info) {
  size_t argc = 1;
  napi_value args[1] = {nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
  std::string url = ReadString(env, args[0]);
  auto start = ResolveTop<StartHttpTestFn>("dengy_start_http_test");
  BRIDGE_LOG("startHttpTest url=%{public}s symbol=%{public}s", url.c_str(),
             start == nullptr ? "MISSING" : "ok");
  napi_value result = nullptr;
  napi_create_int32(env, start == nullptr ? 0 : start(url.c_str()), &result);
  return result;
}

napi_value HttpTestRunning(napi_env env, napi_callback_info) {
  auto running = ResolveTop<HttpTestRunningFn>("dengy_http_test_running");
  napi_value result = nullptr;
  napi_create_int32(env, running == nullptr ? 0 : running(), &result);
  return result;
}

napi_value HttpTestResult(napi_env env, napi_callback_info) {
  auto get = ResolveTop<HttpTestResultFn>("dengy_http_test_result");
  const char* text = get == nullptr ? nullptr : get();
  napi_value result = nullptr;
  if (text == nullptr) {
    napi_get_null(env, &result);
  } else {
    napi_create_string_utf8(env, text, NAPI_AUTO_LENGTH, &result);
  }
  return result;
}

napi_threadsafe_function g_httpTsfn = nullptr;
napi_ref g_executor = nullptr;

struct HttpDispatch {
  std::string json;
};

void OnDispatchToJs(napi_env env, napi_value, void*,
                    void* data) {
  auto* pending = static_cast<HttpDispatch*>(data);
  std::unique_ptr<HttpDispatch> guard(pending);
  if (g_executor == nullptr) {
    BRIDGE_LOG("dispatch dropped: executor not registered");
    return;
  }
  napi_value executor = nullptr;
  napi_get_reference_value(env, g_executor, &executor);
  if (executor == nullptr) {
    BRIDGE_LOG("dispatch dropped: executor ref null");
    return;
  }
  napi_value arg = nullptr;
  napi_create_string_utf8(env, pending->json.c_str(), NAPI_AUTO_LENGTH, &arg);
  napi_value undefined = nullptr;
  napi_get_undefined(env, &undefined);
  napi_status st = napi_call_function(env, undefined, executor, 1, &arg, nullptr);
  BRIDGE_LOG("dispatch to js: status=%{public}d", st);
  if (st != napi_ok) {
    napi_value exc = nullptr;
    napi_get_and_clear_last_exception(env, &exc);
    napi_value msg = nullptr;
    napi_coerce_to_string(env, exc, &msg);
    char buf[256] = {0};
    size_t copied = 0;
    napi_get_value_string_utf8(env, msg, buf, sizeof(buf), &copied);
    BRIDGE_LOG("executor threw: %{public}s", buf);
  }
}

napi_value RegisterHttpExecutor(napi_env env, napi_callback_info info) {
  size_t argc = 1;
  napi_value args[1] = {nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
  if (argc < 1) {
    return nullptr;
  }
  if (g_executor != nullptr) {
    napi_delete_reference(env, g_executor);
    g_executor = nullptr;
  }
  napi_create_reference(env, args[0], 1, &g_executor);
  if (g_httpTsfn == nullptr) {
    napi_value async_name = nullptr;
    napi_create_string_utf8(env, "dengy_http", NAPI_AUTO_LENGTH, &async_name);
    napi_create_threadsafe_function(env, nullptr, nullptr, async_name, 0, 1,
                                    nullptr, nullptr, nullptr, OnDispatchToJs,
                                    &g_httpTsfn);
  }
  return nullptr;
}

using HttpCompleteFn = void (*)(int64_t, int32_t, int32_t, char*, int32_t, char*, int32_t);
using HttpStreamChunkFn = int32_t (*)(int64_t, char*, int32_t);
using HttpStreamEndFn = void (*)(int64_t, int32_t, char*, int32_t);

HttpCompleteFn ResolveHttpComplete() {
  static HttpCompleteFn cached = [] {
    void* handle = dlopen("libdengyui.so", RTLD_NOW | RTLD_GLOBAL);
    return reinterpret_cast<HttpCompleteFn>(
        handle ? dlsym(handle, "dengy_http_complete") : nullptr);
  }();
  return cached;
}

HttpStreamChunkFn ResolveHttpStreamChunk() {
  static HttpStreamChunkFn cached = [] {
    void* handle = dlopen("libdengyui.so", RTLD_NOW | RTLD_GLOBAL);
    return reinterpret_cast<HttpStreamChunkFn>(
        handle ? dlsym(handle, "dengy_http_stream_chunk") : nullptr);
  }();
  return cached;
}

HttpStreamEndFn ResolveHttpStreamEnd() {
  static HttpStreamEndFn cached = [] {
    void* handle = dlopen("libdengyui.so", RTLD_NOW | RTLD_GLOBAL);
    return reinterpret_cast<HttpStreamEndFn>(
        handle ? dlsym(handle, "dengy_http_stream_end") : nullptr);
  }();
  return cached;
}

napi_value SubmitHttpStreamChunk(napi_env env, napi_callback_info info) {
  size_t argc = 2;
  napi_value args[2] = {nullptr, nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

  double id_num = 0;
  napi_get_value_double(env, args[0], &id_num);
  void* data = nullptr;
  size_t len = 0;
  int32_t cont = 0;
  if (argc >= 2 && args[1] != nullptr &&
      napi_get_arraybuffer_info(env, args[1], &data, &len) == napi_ok) {
    auto fn = ResolveHttpStreamChunk();
    if (fn != nullptr) {
      cont = fn(static_cast<int64_t>(id_num), static_cast<char*>(data),
                static_cast<int32_t>(len));
    }
  }
  napi_value out = nullptr;
  napi_create_int32(env, cont, &out);
  return out;
}

napi_value SubmitHttpStreamEnd(napi_env env, napi_callback_info info) {
  size_t argc = 3;
  napi_value args[3] = {nullptr, nullptr, nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

  double id_num = 0;
  int32_t status = 0;
  napi_get_value_double(env, args[0], &id_num);
  napi_get_value_int32(env, args[1], &status);
  std::string headers = (argc >= 3 && args[2] != nullptr) ? ReadString(env, args[2]) : std::string();

  auto fn = ResolveHttpStreamEnd();
  if (fn != nullptr) {
    fn(static_cast<int64_t>(id_num), status, headers.data(),
       static_cast<int32_t>(headers.size()));
  }
  return nullptr;
}

napi_value SubmitHttpResult(napi_env env, napi_callback_info info) {
  size_t argc = 5;
  napi_value args[5] = {nullptr, nullptr, nullptr, nullptr, nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

  double id_num = 0;
  int32_t status = 0;
  int32_t binary = 0;
  napi_get_value_double(env, args[0], &id_num);
  napi_get_value_int32(env, args[1], &status);
  napi_get_value_int32(env, args[2], &binary);
  std::string b64 = ReadString(env, args[3]);
  std::string headers = (argc >= 5 && args[4] != nullptr) ? ReadString(env, args[4]) : std::string();

  auto complete = ResolveHttpComplete();
  BRIDGE_LOG("submitHttpResult id=%{public}lld status=%{public}d binary=%{public}d b64len=%{public}zu hdrlen=%{public}zu complete=%{public}s",
             static_cast<long long>(id_num), status, binary, b64.size(), headers.size(),
             complete == nullptr ? "MISSING" : "ok");
  if (complete != nullptr) {
    complete(static_cast<int64_t>(id_num), status, binary, b64.data(),
             static_cast<int32_t>(b64.size()), headers.data(),
             static_cast<int32_t>(headers.size()));
  }
  return nullptr;
}

using AppInitFn = int32_t (*)(const char*);
using HomeCategoriesFn = const char* (*)();
using FetchCategoryFn = int32_t (*)(const char*, int32_t);
using SearchAllFn = int32_t (*)(const char*);
using TaskRunningFn = int32_t (*)();
using TaskResultFn = const char* (*)();
using CancelSearchFn = int32_t (*)();
using RemoveHistoryFn = int32_t (*)(const char*);
using VoidIntFn = int32_t (*)();
using StringFn = const char* (*)();

napi_value AppInit(napi_env env, napi_callback_info info) {
  size_t argc = 1;
  napi_value args[1] = {nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
  std::string dir = ReadString(env, args[0]);
  auto init = ResolveTop<AppInitFn>("dengy_app_init");
  napi_value result = nullptr;
  napi_create_int32(env, init == nullptr ? 0 : init(dir.c_str()), &result);
  return result;
}

napi_value HomeCategories(napi_env env, napi_callback_info) {
  auto get = ResolveTop<HomeCategoriesFn>("dengy_home_categories");
  if (get == nullptr) {
    napi_value result = nullptr;
    napi_create_string_utf8(env, "[]", NAPI_AUTO_LENGTH, &result);
    return result;
  }
  return WrapString(env, get());
}

napi_value FetchCategory(napi_env env, napi_callback_info info) {
  size_t argc = 2;
  napi_value args[2] = {nullptr, nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
  std::string category = ReadString(env, args[0]);
  int32_t page = 0;
  napi_get_value_int32(env, args[1], &page);
  auto fetch = ResolveTop<FetchCategoryFn>("dengy_fetch_category");
  napi_value result = nullptr;
  napi_create_int32(env, fetch == nullptr ? 0 : fetch(category.c_str(), page),
                    &result);
  return result;
}

napi_value SearchAll(napi_env env, napi_callback_info info) {
  size_t argc = 1;
  napi_value args[1] = {nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
  std::string keyword = ReadString(env, args[0]);
  auto search = ResolveTop<SearchAllFn>("dengy_search_all");
  int32_t ret = search == nullptr ? 0 : search(keyword.c_str());
  BRIDGE_LOG("searchAll done ret=%{public}d", ret);
  napi_value result = nullptr;
  napi_create_int32(env, ret, &result);
  return result;
}

napi_value TaskRunning(napi_env env, napi_callback_info) {
  auto running = ResolveTop<TaskRunningFn>("dengy_task_running");
  napi_value result = nullptr;
  napi_create_int32(env, running == nullptr ? 0 : running(), &result);
  return result;
}

napi_value TaskResult(napi_env env, napi_callback_info) {
  auto get = ResolveTop<TaskResultFn>("dengy_task_result");
  const char* text = get == nullptr ? nullptr : get();
  napi_value result = nullptr;
  if (text == nullptr) {
    napi_get_null(env, &result);
  } else {
    napi_create_string_utf8(env, text, NAPI_AUTO_LENGTH, &result);
  }
  return result;
}

napi_value CancelSearch(napi_env env, napi_callback_info) {
  auto cancel = ResolveTop<CancelSearchFn>("dengy_cancel_search");
  napi_value result = nullptr;
  napi_create_int32(env, cancel == nullptr ? 0 : cancel(), &result);
  return result;
}

napi_value StartSuggest(napi_env env, napi_callback_info info) {
  size_t argc = 1;
  napi_value args[1] = {nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
  std::string keyword = ReadString(env, args[0]);
  auto start = ResolveTop<RemoveHistoryFn>("dengy_start_suggest");
  napi_value result = nullptr;
  napi_create_int32(env, start == nullptr ? 0 : start(keyword.c_str()),
                    &result);
  return result;
}

napi_value SuggestResult(napi_env env, napi_callback_info) {
  auto get = ResolveTop<StringFn>("dengy_suggest_result");
  return WrapString(env, get == nullptr ? "[]" : get());
}

napi_value GetHistory(napi_env env, napi_callback_info) {
  auto get = ResolveTop<StringFn>("dengy_get_history");
  const char* text = get == nullptr ? nullptr : get();
  napi_value result = nullptr;
  if (text == nullptr) {
    napi_create_string_utf8(env, "[]", NAPI_AUTO_LENGTH, &result);
  } else {
    napi_create_string_utf8(env, text, NAPI_AUTO_LENGTH, &result);
  }
  return result;
}

napi_value RefreshHistory(napi_env env, napi_callback_info) {
  auto refresh = ResolveTop<VoidIntFn>("dengy_refresh_history");
  napi_value result = nullptr;
  napi_create_int32(env, refresh == nullptr ? 0 : refresh(), &result);
  return result;
}

napi_value RemoveHistory(napi_env env, napi_callback_info info) {
  size_t argc = 1;
  napi_value args[1] = {nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
  std::string keyword = ReadString(env, args[0]);
  auto remove = ResolveTop<RemoveHistoryFn>("dengy_remove_history");
  napi_value result = nullptr;
  napi_create_int32(env, remove == nullptr ? 0 : remove(keyword.c_str()),
                    &result);
  return result;
}

napi_value ClearHistory(napi_env env, napi_callback_info) {
  auto clear = ResolveTop<VoidIntFn>("dengy_clear_history");
  napi_value result = nullptr;
  napi_create_int32(env, clear == nullptr ? 0 : clear(), &result);
  return result;
}

using VideoSurfaceFn = void (*)(uint64_t);

napi_value SetVideoSurfaceId(napi_env env, napi_callback_info info) {
  ClearPendingException(env);
  size_t argc = 1;
  napi_value args[1] = {nullptr};
  if (napi_get_cb_info(env, info, &argc, args, nullptr, nullptr) != napi_ok ||
      argc < 1 || args[0] == nullptr) {
    BRIDGE_LOG("setVideoSurfaceId: no surfaceId argument");
    return nullptr;
  }
  const std::string text = ReadString(env, args[0]);
  auto fn = ResolveTop<VideoSurfaceFn>("dengy_set_video_surface");
  if (fn == nullptr) {
    BRIDGE_LOG("setVideoSurfaceId: dengy_set_video_surface missing");
    return nullptr;
  }
  fn(static_cast<uint64_t>(strtoull(text.c_str(), nullptr, 10)));
  BRIDGE_LOG("setVideoSurfaceId: %{public}s", text.c_str());
  return nullptr;
}

napi_value ClearVideoSurfaceId(napi_env env, napi_callback_info info) {
  ClearPendingException(env);
  size_t argc = 1;
  napi_value args[1] = {nullptr};
  if (napi_get_cb_info(env, info, &argc, args, nullptr, nullptr) != napi_ok ||
      argc < 1 || args[0] == nullptr) {
    return nullptr;
  }
  const std::string text = ReadString(env, args[0]);
  auto fn = ResolveTop<VideoSurfaceFn>("dengy_clear_video_surface");
  if (fn == nullptr) {
    BRIDGE_LOG("clearVideoSurfaceId: dengy_clear_video_surface missing");
    return nullptr;
  }
  fn(static_cast<uint64_t>(strtoull(text.c_str(), nullptr, 10)));
  BRIDGE_LOG("clearVideoSurfaceId: %{public}s", text.c_str());
  return nullptr;
}

using SetLandscapeFn = void (*)(int32_t);

napi_value SetLandscape(napi_env env, napi_callback_info info) {
  ClearPendingException(env);
  size_t argc = 1;
  napi_value args[1] = {nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
  int32_t landscape = 0;
  if (argc >= 1 && args[0] != nullptr) {
    napi_get_value_int32(env, args[0], &landscape);
  }
  auto fn = ResolveTop<SetLandscapeFn>("dengy_set_landscape");
  if (fn != nullptr) fn(landscape);
  return nullptr;
}

using SetScreenInfoFn = void (*)(float);

napi_value SetScreenInfo(napi_env env, napi_callback_info info) {
  ClearPendingException(env);
  size_t argc = 1;
  napi_value args[1] = {nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
  double brightness = -1.0;
  if (argc >= 1 && args[0] != nullptr) napi_get_value_double(env, args[0], &brightness);
  auto fn = ResolveTop<SetScreenInfoFn>("dengy_set_screen_info");
  BRIDGE_LOG("setScreenInfo: brightness=%{public}f resolved=%{public}d",
             static_cast<float>(brightness), fn != nullptr ? 1 : 0);
  if (fn != nullptr) {
    fn(static_cast<float>(brightness));
  }
  return nullptr;
}

using DispatchBackFn = int32_t (*)();

napi_value DispatchBack(napi_env env, napi_callback_info info) {
  ClearPendingException(env);
  size_t argc = 0;
  napi_get_cb_info(env, info, &argc, nullptr, nullptr, nullptr);
  int32_t handled = 0;
  auto fn = ResolveTop<DispatchBackFn>("dengy_ui_back");
  if (fn != nullptr) handled = fn();
  BRIDGE_LOG("dispatchBack: handled=%{public}d", handled);
  napi_value result = nullptr;
  napi_create_int32(env, handled, &result);
  return result;
}

napi_threadsafe_function g_orientTsfn = nullptr;
napi_ref g_orientSink = nullptr;

struct OrientRequest {
  int32_t landscape;
};

void OnOrientationToJs(napi_env env, napi_value, void*,
                       void* data) {
  std::unique_ptr<OrientRequest> req(static_cast<OrientRequest*>(data));
  if (g_orientSink == nullptr) {
    BRIDGE_LOG("orientation dropped: sink not registered");
    return;
  }
  napi_value sink = nullptr;
  napi_get_reference_value(env, g_orientSink, &sink);
  if (sink == nullptr) {
    BRIDGE_LOG("orientation dropped: sink ref null");
    return;
  }
  napi_value arg = nullptr;
  napi_value undefined = nullptr;
  napi_get_undefined(env, &undefined);
  napi_create_int32(env, req->landscape, &arg);
  napi_status st = napi_call_function(env, undefined, sink, 1, &arg, nullptr);
  BRIDGE_LOG("orientation to js: %{public}d status=%{public}d", req->landscape, st);
  if (st != napi_ok) {
    napi_value exc = nullptr;
    napi_get_and_clear_last_exception(env, &exc);
  }
}

napi_value RegisterOrientationSink(napi_env env, napi_callback_info info) {
  ClearPendingException(env);
  size_t argc = 1;
  napi_value args[1] = {nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
  if (argc < 1 || args[0] == nullptr) {
    BRIDGE_LOG("registerOrientationSink: no callback");
    return nullptr;
  }
  if (g_orientSink != nullptr) {
    napi_delete_reference(env, g_orientSink);
    g_orientSink = nullptr;
  }
  napi_create_reference(env, args[0], 1, &g_orientSink);
  if (g_orientTsfn == nullptr) {
    napi_value async_name = nullptr;
    napi_create_string_utf8(env, "dengy_orientation", NAPI_AUTO_LENGTH,
                            &async_name);
    napi_create_threadsafe_function(env, nullptr, nullptr, async_name, 0, 1,
                                    nullptr, nullptr, nullptr, OnOrientationToJs,
                                    &g_orientTsfn);
  }
  BRIDGE_LOG("orientation sink registered");
  return nullptr;
}

using SetAppVersionFn = void (*)(const char*, int64_t, int32_t);

napi_value SetAppVersion(napi_env env, napi_callback_info info) {
  ClearPendingException(env);
  size_t argc = 3;
  napi_value args[3] = {nullptr, nullptr, nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
  std::string name;
  int64_t code = 0;
  int32_t debug = 0;
  if (argc >= 1 && args[0] != nullptr) name = ReadString(env, args[0]);
  if (argc >= 2 && args[1] != nullptr) napi_get_value_int64(env, args[1], &code);
  if (argc >= 3 && args[2] != nullptr) napi_get_value_int32(env, args[2], &debug);
  auto fn = ResolveTop<SetAppVersionFn>("dengy_set_app_version");
  if (fn == nullptr) {
    BRIDGE_LOG("setAppVersion: dengy_set_app_version missing");
    return nullptr;
  }
  fn(name.c_str(), code, debug);
  BRIDGE_LOG("setAppVersion: %{public}s (%{public}lld) debug=%{public}d", name.c_str(),
             static_cast<long long>(code), debug);
  return nullptr;
}

napi_threadsafe_function g_shellTsfn = nullptr;
napi_ref g_shellSink = nullptr;

struct ShellCall {
  int32_t op;
  std::string arg;
};

void OnShellToJs(napi_env env, napi_value, void*,
                 void* data) {
  std::unique_ptr<ShellCall> call(static_cast<ShellCall*>(data));
  if (env == nullptr || call == nullptr) return;
  if (g_shellSink == nullptr) {
    BRIDGE_LOG("shell call dropped: sink not registered");
    return;
  }
  napi_value sink = nullptr;
  napi_get_reference_value(env, g_shellSink, &sink);
  if (sink == nullptr) {
    BRIDGE_LOG("shell call dropped: sink ref null");
    return;
  }
  napi_value undefined = nullptr;
  napi_get_undefined(env, &undefined);
  napi_value argv[2] = {nullptr, nullptr};
  napi_create_int32(env, call->op, &argv[0]);
  napi_create_string_utf8(env, call->arg.c_str(), NAPI_AUTO_LENGTH, &argv[1]);
  napi_status st = napi_call_function(env, undefined, sink, 2, argv, nullptr);
  BRIDGE_LOG("shell call to js: op=%{public}d status=%{public}d", call->op, st);
  if (st != napi_ok) {
    napi_value exc = nullptr;
    napi_get_and_clear_last_exception(env, &exc);
  }
}

napi_value RegisterShellSink(napi_env env, napi_callback_info info) {
  ClearPendingException(env);
  size_t argc = 1;
  napi_value args[1] = {nullptr};
  napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
  if (argc < 1 || args[0] == nullptr) {
    BRIDGE_LOG("registerShellSink: no callback");
    return nullptr;
  }
  if (g_shellSink != nullptr) {
    napi_delete_reference(env, g_shellSink);
    g_shellSink = nullptr;
  }
  napi_create_reference(env, args[0], 1, &g_shellSink);
  if (g_shellTsfn == nullptr) {
    napi_value async_name = nullptr;
    napi_create_string_utf8(env, "dengy_shell", NAPI_AUTO_LENGTH, &async_name);
    napi_create_threadsafe_function(env, nullptr, nullptr, async_name, 0, 1,
                                    nullptr, nullptr, nullptr, OnShellToJs,
                                    &g_shellTsfn);
  }
  BRIDGE_LOG("shell sink registered");
  return nullptr;
}

napi_value Init(napi_env env, napi_value exports) {
  BRIDGE_LOG("module init v8");
  androidx_compose_ui_arkui_init(reinterpret_cast<void*>(env),
                                 reinterpret_cast<void*>(exports));
  napi_property_descriptor desc[] = {
      {"registerHttpExecutor", nullptr, RegisterHttpExecutor, nullptr, nullptr,
       nullptr, napi_default, nullptr},
      {"submitHttpResult", nullptr, SubmitHttpResult, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"submitHttpStreamChunk", nullptr, SubmitHttpStreamChunk, nullptr, nullptr,
       nullptr, napi_default, nullptr},
      {"submitHttpStreamEnd", nullptr, SubmitHttpStreamEnd, nullptr, nullptr,
       nullptr, napi_default, nullptr},
      {"startHttpTest", nullptr, StartHttpTest, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"httpTestRunning", nullptr, HttpTestRunning, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"httpTestResult", nullptr, HttpTestResult, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"appInit", nullptr, AppInit, nullptr, nullptr, nullptr, napi_default,
       nullptr},
      {"homeCategories", nullptr, HomeCategories, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"fetchCategory", nullptr, FetchCategory, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"searchAll", nullptr, SearchAll, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"taskRunning", nullptr, TaskRunning, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"taskResult", nullptr, TaskResult, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"cancelSearch", nullptr, CancelSearch, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"startSuggest", nullptr, StartSuggest, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"suggestResult", nullptr, SuggestResult, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"getHistory", nullptr, GetHistory, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"refreshHistory", nullptr, RefreshHistory, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"removeHistory", nullptr, RemoveHistory, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"clearHistory", nullptr, ClearHistory, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"MainArkUIViewController", nullptr, MainArkUIViewController, nullptr,
       nullptr, nullptr, napi_default, nullptr},
      {"setVideoSurfaceId", nullptr, SetVideoSurfaceId, nullptr, nullptr,
       nullptr, napi_default, nullptr},
      {"clearVideoSurfaceId", nullptr, ClearVideoSurfaceId, nullptr, nullptr,
       nullptr, napi_default, nullptr},
      {"setLandscape", nullptr, SetLandscape, nullptr, nullptr,
       nullptr, napi_default, nullptr},
      {"registerOrientationSink", nullptr, RegisterOrientationSink, nullptr,
       nullptr, nullptr, napi_default, nullptr},
      {"setAppVersion", nullptr, SetAppVersion, nullptr, nullptr, nullptr,
       napi_default, nullptr},
    {"setScreenInfo", nullptr, SetScreenInfo, nullptr, nullptr, nullptr, napi_default, nullptr},
    {"dispatchBack", nullptr, DispatchBack, nullptr, nullptr, nullptr, napi_default, nullptr},
      {"registerShellSink", nullptr, RegisterShellSink, nullptr, nullptr,
       nullptr, napi_default, nullptr},
      {"nativeCreateRootNode", nullptr, NativeCreateRootNode, nullptr, nullptr,
       nullptr, napi_default, nullptr},
      {"nativeOHRenderNodeDraw", nullptr, NativeRenderNodeDraw, nullptr, nullptr,
       nullptr, napi_default, nullptr},
      {"nativeOHRenderNotifyRedraw", nullptr, NativeRenderNodeNotifyRedraw,
       nullptr, nullptr, nullptr, napi_default, nullptr},
      {"nativeRegisterNodeConstructor", nullptr, NativeRegisterNodeConstructor,
       nullptr, nullptr, nullptr, napi_default, nullptr},
      {"nativeRegisterNodeStatusModifyConstructor", nullptr,
       NativeRegisterNodeStatusModifyConstructor, nullptr, nullptr, nullptr,
       napi_default, nullptr},
      {"nativeSetPixelRatio", nullptr, NativeSetPixelRatio, nullptr, nullptr,
       nullptr, napi_default, nullptr},
  };
  napi_define_properties(env, exports, sizeof(desc) / sizeof(desc[0]), desc);
  return exports;
}

napi_module g_module = {1, 0, nullptr, Init, "entry", nullptr, {0}};

}

extern "C" {

__attribute__((visibility("default"))) int dengy_http_submit(const char* json) {
  if (json == nullptr || g_httpTsfn == nullptr) {
    BRIDGE_LOG("submit refused: tsfn=%{public}s",
               g_httpTsfn == nullptr ? "null" : "ok");
    return -1;
  }
  auto* pending = new HttpDispatch{std::string(json)};
  if (napi_call_threadsafe_function(g_httpTsfn, pending,
                                    napi_tsfn_blocking) != napi_ok) {
    delete pending;
    BRIDGE_LOG("submit: tsfn call failed");
    return -1;
  }
  BRIDGE_LOG("submit: queued json len=%{public}zu", strlen(json));
  return 0;
}

__attribute__((visibility("default"))) int dengy_request_orientation(
    int32_t landscape) {
  if (g_orientTsfn == nullptr) return 0;
  auto* req = new OrientRequest{landscape};
  napi_status st =
      napi_call_threadsafe_function(g_orientTsfn, req, napi_tsfn_nonblocking);
  if (st != napi_ok) {
    delete req;
    return 0;
  }
  return 1;
}

__attribute__((visibility("default"))) int dengy_shell_call(int32_t op,
                                                            const char* arg) {
  if (arg == nullptr || g_shellTsfn == nullptr) {
    BRIDGE_LOG("shell call refused: tsfn=%{public}s",
               g_shellTsfn == nullptr ? "null" : "ok");
    return 0;
  }
  auto* call = new ShellCall{op, std::string(arg)};
  napi_status st =
      napi_call_threadsafe_function(g_shellTsfn, call, napi_tsfn_nonblocking);
  if (st != napi_ok) {
    delete call;
    BRIDGE_LOG("shell call failed: status=%{public}d", st);
    return 0;
  }
  return 1;
}

}

extern "C" __attribute__((constructor)) void RegisterDengYingModule() {
  napi_module_register(&g_module);
}
