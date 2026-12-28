#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <jni.h>
#include <jvmti.h>

#include <cstring>
#include <fstream>
#include <string>
#include <vector>

#include "status.h"

namespace {

constexpr char kGameVersion[] = "1.21.11";
#define INJECT "com/eclipseware/imnotcheatingyouare/client/inject/"

HMODULE g_self = nullptr;
JavaVM* g_vm = nullptr;
jclass g_hooks = nullptr;
jmethodID g_transform = nullptr;
void write_error_log(const std::string& text) {
    wchar_t dir[MAX_PATH + 1];
    if (GetTempPathW(MAX_PATH + 1, dir) == 0) return;
    std::wstring path = std::wstring(dir) + L"MarlowClient-" +
                        std::to_wstring(GetCurrentProcessId()) + L".log";
    std::ofstream(path.c_str(), std::ios::binary) << text;
}

std::string to_std(JNIEnv* env, jstring s) {
    if (s == nullptr) return "";
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}
Status java_error(JNIEnv* env) {
    jthrowable error = env->ExceptionOccurred();
    env->ExceptionClear();
    if (error != nullptr) {
        jclass writer_cls = env->FindClass("java/io/StringWriter");
        jobject writer = env->NewObject(writer_cls, env->GetMethodID(writer_cls, "<init>", "()V"));
        jclass print_cls = env->FindClass("java/io/PrintWriter");
        jobject printer = env->NewObject(
            print_cls, env->GetMethodID(print_cls, "<init>", "(Ljava/io/Writer;)V"), writer);
        env->CallVoidMethod(error,
            env->GetMethodID(env->GetObjectClass(error), "printStackTrace", "(Ljava/io/PrintWriter;)V"),
            printer);
        auto text = static_cast<jstring>(env->CallObjectMethod(
            writer, env->GetMethodID(writer_cls, "toString", "()Ljava/lang/String;")));
        write_error_log(to_std(env, text));
        env->ExceptionClear();
    }
    return kJavaError;
}
bool is_active(JNIEnv* env, jclass boot) {
    jfieldID active = env->GetStaticFieldID(boot, "active", "Z");
    if (active == nullptr) {
        env->ExceptionClear();
        return false;
    }
    return env->GetStaticBooleanField(boot, active) == JNI_TRUE;
}

struct Game {
    jobject loader = nullptr;
    int client_resource = 0;
};

Status find_game(JNIEnv* env, jvmtiEnv* jvmti, Game& game) {
    jint count = 0;
    jclass* classes = nullptr;
    if (jvmti->GetLoadedClasses(&count, &classes) != JVMTI_ERROR_NONE) return kJvmAccessFailed;

    jclass main_class = nullptr;
    jclass fabric_class = nullptr;
    bool mojang_names = false;
    bool injected = false;
    for (jint i = 0; i < count; ++i) {
        char* sig = nullptr;
        jclass keep = nullptr;
        if (jvmti->GetClassSignature(classes[i], &sig, nullptr) == JVMTI_ERROR_NONE && sig) {
            if (!std::strcmp(sig, "Lnet/minecraft/client/main/Main;")) keep = main_class = classes[i];
            else if (!std::strcmp(sig, "Lnet/minecraft/class_310;")) keep = fabric_class = classes[i];
            else if (!std::strcmp(sig, "Lnet/minecraft/client/Minecraft;")) mojang_names = true;
            else if (!std::strcmp(sig, "L" INJECT "Boot;")) injected = injected || is_active(env, classes[i]);
            jvmti->Deallocate(reinterpret_cast<unsigned char*>(sig));
        }
        if (keep == nullptr) env->DeleteLocalRef(classes[i]);
    }
    jvmti->Deallocate(reinterpret_cast<unsigned char*>(classes));

    if (injected) return kAlreadyInjected;
    if (mojang_names) return kUnsupportedNames;
    jclass anchor = fabric_class ? fabric_class : main_class;
    if (anchor == nullptr) return kNotMinecraft;
    game.client_resource = fabric_class ? RES_CLIENT_INTERMEDIARY : RES_CLIENT_OFFICIAL;
    if (jvmti->GetClassLoader(anchor, &game.loader) != JVMTI_ERROR_NONE || game.loader == nullptr) {
        return kNotMinecraft;
    }
    return kOk;
}
Status check_version(JNIEnv* env, jobject loader) {
    jclass loader_cls = env->FindClass("java/lang/ClassLoader");
    jobject stream = env->CallObjectMethod(loader,
        env->GetMethodID(loader_cls, "getResourceAsStream", "(Ljava/lang/String;)Ljava/io/InputStream;"),
        env->NewStringUTF("version.json"));
    if (env->ExceptionCheck()) return java_error(env);
    if (stream == nullptr) return kWrongVersion;
    auto bytes = static_cast<jbyteArray>(env->CallObjectMethod(
        stream, env->GetMethodID(env->FindClass("java/io/InputStream"), "readAllBytes", "()[B")));
    if (env->ExceptionCheck()) return java_error(env);

    std::string json(static_cast<size_t>(env->GetArrayLength(bytes)), '\0');
    env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(json.size()), reinterpret_cast<jbyte*>(json.data()));
    size_t at = json.find("\"id\"");
    if (at != std::string::npos) at = json.find('"', at + 4);
    if (at == std::string::npos) return kWrongVersion;
    const std::string id = json.substr(at + 1, json.find('"', at + 1) - at - 1);
    return id == kGameVersion ? kOk : kWrongVersion;
}
jbyteArray resource(JNIEnv* env, int id) {
    HRSRC found = FindResourceW(g_self, MAKEINTRESOURCEW(id), MAKEINTRESOURCEW(10));
    if (found == nullptr) return nullptr;
    const auto size = static_cast<jsize>(SizeofResource(g_self, found));
    const void* bytes = LockResource(LoadResource(g_self, found));
    jbyteArray array = env->NewByteArray(size);
    if (array != nullptr) env->SetByteArrayRegion(array, 0, size, static_cast<const jbyte*>(bytes));
    return array;
}

jclass define(JNIEnv* env, jobject loader, int id, const char* name) {
    HRSRC found = FindResourceW(g_self, MAKEINTRESOURCEW(id), MAKEINTRESOURCEW(10));
    if (found == nullptr) return nullptr;
    const void* bytes = LockResource(LoadResource(g_self, found));
    const auto size = static_cast<jsize>(SizeofResource(g_self, found));
    return env->DefineClass(name, loader, static_cast<const jbyte*>(bytes), size);
}

Status open_client(JNIEnv* env, const Game& game, jobject& client) {
    jclass loader_cls = env->FindClass("java/net/URLClassLoader");
    jobjectArray no_urls = env->NewObjectArray(0, env->FindClass("java/net/URL"), nullptr);
    jmethodID create = env->GetMethodID(loader_cls, "<init>", "([Ljava/net/URL;Ljava/lang/ClassLoader;)V");
    jobject first = env->NewObject(loader_cls, create, no_urls, game.loader);
    if (env->ExceptionCheck()) return java_error(env);

    jclass memory = define(env, first, RES_LOADER_CLASS, INJECT "MemoryLoader");
    if (memory == nullptr || !define(env, first, RES_LOADER_HANDLER, INJECT "MemoryLoader$1") ||
        !define(env, first, RES_LOADER_CONNECTION, INJECT "MemoryLoader$1$1")) {
        return env->ExceptionCheck() ? java_error(env) : kBadPayload;
    }
    jbyteArray classes = resource(env, game.client_resource);
    jbyteArray common = resource(env, RES_CLIENT_COMMON);
    if (env->ExceptionCheck()) return java_error(env);
    if (classes == nullptr || common == nullptr) return kBadPayload;
    jmethodID open = env->GetStaticMethodID(memory, "open", "(Ljava/lang/ClassLoader;[B[B)Ljava/lang/ClassLoader;");
    if (open == nullptr) return java_error(env);
    client = env->CallStaticObjectMethod(memory, open, game.loader, classes, common);
    return env->ExceptionCheck() ? java_error(env) : kOk;
}

jclass load(JNIEnv* env, jobject client, const char* name) {
    jclass loader_cls = env->FindClass("java/lang/ClassLoader");
    jmethodID load_class = env->GetMethodID(loader_cls, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;");
    return static_cast<jclass>(env->CallObjectMethod(client, load_class, env->NewStringUTF(name)));
}

void JNICALL on_class(jvmtiEnv* jvmti, JNIEnv* env, jclass changed, jobject, const char* name, jobject, jint size,
                      const unsigned char* body, jint* new_size, unsigned char** new_body) {
    if (changed == nullptr || name == nullptr) return;
    jbyteArray original = env->NewByteArray(size);
    if (original == nullptr) {
        env->ExceptionClear();
        return;
    }
    env->SetByteArrayRegion(original, 0, size, reinterpret_cast<const jbyte*>(body));
    jstring java_name = env->NewStringUTF(name);
    auto result = static_cast<jbyteArray>(env->CallStaticObjectMethod(g_hooks, g_transform, java_name, original));
    if (env->ExceptionCheck()) {
        java_error(env);
    } else if (result != nullptr) {
        const jsize length = env->GetArrayLength(result);
        unsigned char* copy = nullptr;
        if (jvmti->Allocate(length, &copy) == JVMTI_ERROR_NONE) {
            env->GetByteArrayRegion(result, 0, length, reinterpret_cast<jbyte*>(copy));
            *new_size = length;
            *new_body = copy;
        }
    }
    env->DeleteLocalRef(result);
    env->DeleteLocalRef(java_name);
    env->DeleteLocalRef(original);
}

jint JNICALL retransform(JNIEnv* env, jclass, jobjectArray targets, jboolean hooks) {
    jvmtiEnv* jvmti = nullptr;
    if (g_vm->GetEnv(reinterpret_cast<void**>(&jvmti), JVMTI_VERSION_1_2) != JNI_OK) return JVMTI_ERROR_INTERNAL;
    jvmtiCapabilities wanted{};
    wanted.can_retransform_classes = 1;
    jvmtiError error = jvmti->AddCapabilities(&wanted);
    if (error == JVMTI_ERROR_NONE && hooks) {
        jvmtiEventCallbacks callbacks{};
        callbacks.ClassFileLoadHook = on_class;
        error = jvmti->SetEventCallbacks(&callbacks, sizeof(callbacks));
        if (error == JVMTI_ERROR_NONE) {
            error = jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr);
        }
    }
    if (error == JVMTI_ERROR_NONE) {
        const jsize count = env->GetArrayLength(targets);
        std::vector<jclass> classes(count);
        for (jsize i = 0; i < count; ++i) {
            classes[i] = static_cast<jclass>(env->GetObjectArrayElement(targets, i));
        }
        error = jvmti->RetransformClasses(count, classes.data());
    }
    jvmti->DisposeEnvironment();
    return error;
}

Status start_client(JNIEnv* env, jobject client) {
    jclass hooks = load(env, client, "com.eclipseware.imnotcheatingyouare.client.inject.Hooks");
    if (hooks == nullptr) return java_error(env);
    jclass natives = load(env, client, "com.eclipseware.imnotcheatingyouare.client.inject.Natives");
    if (natives == nullptr) return java_error(env);
    jclass boot = load(env, client, "com.eclipseware.imnotcheatingyouare.client.inject.Boot");
    if (boot == nullptr) return java_error(env);

    g_transform = env->GetStaticMethodID(hooks, "transform", "(Ljava/lang/String;[B)[B");
    if (g_transform == nullptr) return java_error(env);
    g_hooks = static_cast<jclass>(env->NewWeakGlobalRef(hooks));
    char name[] = "retransform";
    char signature[] = "([Ljava/lang/Class;Z)I";
    JNINativeMethod method{name, signature, reinterpret_cast<void*>(retransform)};
    if (env->RegisterNatives(natives, &method, 1) != JNI_OK) return java_error(env);

    jmethodID start = env->GetStaticMethodID(boot, "start", "(JLjava/lang/String;)I");
    if (start == nullptr) return java_error(env);
    wchar_t file[MAX_PATH + 1] = {};
    const DWORD length = GetModuleFileNameW(g_self, file, MAX_PATH + 1);
    jstring path = env->NewString(reinterpret_cast<const jchar*>(file), static_cast<jsize>(length));
    const jint result = env->CallStaticIntMethod(boot, start, reinterpret_cast<jlong>(g_self), path);
    if (env->ExceptionCheck()) {
        java_error(env);
        return kStartFailed;
    }
    return static_cast<Status>(result);
}

Status run(JNIEnv* env) {
    jvmtiEnv* jvmti = nullptr;
    if (g_vm->GetEnv(reinterpret_cast<void**>(&jvmti), JVMTI_VERSION_1_2) != JNI_OK) return kJvmAccessFailed;
    Game game;
    Status status = find_game(env, jvmti, game);
    jvmti->DisposeEnvironment();
    if (status == kOk) status = check_version(env, game.loader);
    jobject client = nullptr;
    if (status == kOk) status = open_client(env, game, client);
    return status == kOk ? start_client(env, client) : status;
}

}

extern "C" __declspec(dllexport) DWORD WINAPI MarlowStart(LPVOID) {
    HMODULE jvm = GetModuleHandleW(L"jvm.dll");
    if (jvm == nullptr) return kNoJvm;
    using GetVms = jint(JNICALL*)(JavaVM**, jsize, jsize*);
    auto get_vms = reinterpret_cast<GetVms>(GetProcAddress(jvm, "JNI_GetCreatedJavaVMs"));
    jsize count = 0;
    if (get_vms == nullptr || get_vms(&g_vm, 1, &count) != JNI_OK || count < 1) return kNoJvm;

    JNIEnv* env = nullptr;
    char thread_name[] = "Marlow";
    JavaVMAttachArgs args{JNI_VERSION_1_8, thread_name, nullptr};
    if (g_vm->AttachCurrentThreadAsDaemon(reinterpret_cast<void**>(&env), &args) != JNI_OK) return kJvmAccessFailed;
    const Status status = run(env);
    g_vm->DetachCurrentThread();
    return status;
}

BOOL APIENTRY DllMain(HINSTANCE self, DWORD reason, LPVOID) {
    if (reason == DLL_PROCESS_ATTACH) {
        g_self = self;
        DisableThreadLibraryCalls(self);
    }
    return TRUE;
}
