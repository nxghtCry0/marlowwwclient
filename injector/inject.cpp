#define WIN32_LEAN_AND_MEAN
#include "inject.h"

#include <tlhelp32.h>

#include <fstream>
#include <memory>

#include "status.h"

namespace {

constexpr DWORD kInjectFailed = 100;

struct HandleCloser {
    void operator()(HANDLE h) const { if (h && h != INVALID_HANDLE_VALUE) CloseHandle(h); }
};
using Handle = std::unique_ptr<void, HandleCloser>;

BYTE* find_module(DWORD pid, const std::wstring& name_or_path) {
    HANDLE raw;
    do {
        raw = CreateToolhelp32Snapshot(TH32CS_SNAPMODULE, pid);
    } while (raw == INVALID_HANDLE_VALUE && GetLastError() == ERROR_BAD_LENGTH);
    if (raw == INVALID_HANDLE_VALUE) return nullptr;
    Handle snapshot(raw);
    MODULEENTRY32W entry{sizeof(entry)};
    for (BOOL ok = Module32FirstW(raw, &entry); ok; ok = Module32NextW(raw, &entry)) {
        if (!_wcsicmp(entry.szModule, name_or_path.c_str()) || !_wcsicmp(entry.szExePath, name_or_path.c_str())) {
            return entry.modBaseAddr;
        }
    }
    return nullptr;
}

BOOL CALLBACK collect_game(HWND window, LPARAM out) {
    wchar_t cls[32] = {};
    GetClassNameW(window, cls, 32);
    if (!IsWindowVisible(window) || wcscmp(cls, L"GLFW30") != 0) return TRUE;
    DWORD pid = 0;
    GetWindowThreadProcessId(window, &pid);
    if (find_module(pid, L"jvm.dll") == nullptr) return TRUE;
    wchar_t title[128] = {};
    GetWindowTextW(window, title, 128);
    reinterpret_cast<std::vector<Game>*>(out)->push_back({pid, title});
    return TRUE;
}

}

std::vector<Game> find_games() {
    std::vector<Game> games;
    EnumWindows(collect_game, reinterpret_cast<LPARAM>(&games));
    return games;
}

namespace {

std::wstring temp_dir() {
    wchar_t dir[MAX_PATH + 1] = {};
    GetTempPathW(MAX_PATH + 1, dir);
    return dir;
}
std::wstring extract_payload(DWORD pid) {
    HRSRC res = FindResourceW(nullptr, MAKEINTRESOURCEW(RES_PAYLOAD_DLL), MAKEINTRESOURCEW(10));
    if (res == nullptr) return L"";
    const std::wstring path =
        temp_dir() + L"MarlowClient-" + std::to_wstring(pid) + L"-" + std::to_wstring(GetTickCount64()) + L".dll";
    std::ofstream file(path.c_str(), std::ios::binary);
    file.write(static_cast<const char*>(LockResource(LoadResource(nullptr, res))), SizeofResource(nullptr, res));
    file.close();
    return file ? path : L"";
}
bool run_remote(HANDLE process, void* function, void* argument, DWORD timeout_ms, DWORD& exit_code) {
    Handle thread(CreateRemoteThread(process, nullptr, 0,
                                     reinterpret_cast<LPTHREAD_START_ROUTINE>(function), argument, 0, nullptr));
    return thread && WaitForSingleObject(thread.get(), timeout_ms) == WAIT_OBJECT_0 &&
           GetExitCodeThread(thread.get(), &exit_code);
}
size_t start_offset(const std::wstring& dll) {
    HMODULE local = LoadLibraryExW(dll.c_str(), nullptr, DONT_RESOLVE_DLL_REFERENCES);
    if (local == nullptr) return 0;
    auto* proc = reinterpret_cast<BYTE*>(GetProcAddress(local, "MarlowStart"));
    const size_t offset = proc ? proc - reinterpret_cast<BYTE*>(local) : 0;
    FreeLibrary(local);
    return offset;
}

std::wstring describe(DWORD code, DWORD pid) {
    switch (code) {
        case kOk: return L"Injected. The game reloads its textures once, then press Right Shift to open Marlow.";
        case kNoJvm: return L"That process has no Java VM.";
        case kJvmAccessFailed: return L"Could not attach to the game's Java VM.";
        case kNotMinecraft: return L"Minecraft was not found in that process. If it is still starting, try again.";
        case kUnsupportedNames: return L"Only vanilla and Fabric 1.21.11 are supported, not this version or loader.";
        case kWrongVersion: return L"That is not Minecraft 1.21.11.";
        case kAlreadyInjected: return L"Marlow is already in this game. Press Right Shift.";
        case kNotReady: return L"The game is still starting. Try again in a moment.";
        case kQueued: return L"The game is busy loading. The client will start when it finishes.";
        case kBadPayload: return L"The built-in client is damaged. Rebuild the exe.";
        case kModInstalled: return L"Marlow is already installed in this game as a mod.";
        case kJavaError:
        case kStartFailed:
            return L"The client could not start. Details are in %TEMP%\\MarlowClient-" + std::to_wstring(pid) + L".log";
        default: return L"The game closed or returned an unknown code (" + std::to_wstring(code) + L").";
    }
}

bool client_owns_dll(DWORD code) {
    return code == kOk || code == kQueued || code == kStartFailed;
}

template <typename Action>
void each_temp_file(const wchar_t* pattern, Action action) {
    WIN32_FIND_DATAW found{};
    HANDLE search = FindFirstFileW((temp_dir() + pattern).c_str(), &found);
    if (search == INVALID_HANDLE_VALUE) return;
    do {
        action(temp_dir() + found.cFileName);
    } while (FindNextFileW(search, &found));
    FindClose(search);
}

}

void remove_leftovers() {
    each_temp_file(L"MarlowClient-*.dll", [](const std::wstring& path) { DeleteFileW(path.c_str()); });
    each_temp_file(L"marlow-*", [](const std::wstring& path) {
        const std::wstring library = path + L"\\imgui-java64.dll";
        if (DeleteFileW(library.c_str())) RemoveDirectoryW(path.c_str());
    });
}

Result inject(DWORD pid) {
    auto fail = [](const wchar_t* what) {
        return Result{kInjectFailed, std::wstring(what) + L" (Windows error " + std::to_wstring(GetLastError()) + L")"};
    };

    Handle process(OpenProcess(PROCESS_CREATE_THREAD | PROCESS_QUERY_INFORMATION | PROCESS_VM_OPERATION |
                                   PROCESS_VM_READ | PROCESS_VM_WRITE,
                               FALSE, pid));
    if (!process) return fail(L"Could not open the game. If it runs as administrator, run this as administrator too.");

    const std::wstring dll = extract_payload(pid);
    if (dll.empty()) return fail(L"Could not write the client to the temp folder.");

    Result result{kInjectFailed, L""};
    bool keep = false;
    const size_t offset = start_offset(dll);
    const size_t path_bytes = (dll.size() + 1) * sizeof(wchar_t);
    void* remote_path = VirtualAllocEx(process.get(), nullptr, path_bytes, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
    HMODULE kernel32 = GetModuleHandleW(L"kernel32.dll");
    DWORD code = 0;

    if (offset == 0) {
        result = fail(L"Could not read the extracted client. Antivirus may have blocked it.");
    } else if (!remote_path || !WriteProcessMemory(process.get(), remote_path, dll.c_str(), path_bytes, nullptr)) {
        result = fail(L"Could not write to the game's memory.");
    } else if (!run_remote(process.get(), reinterpret_cast<void*>(GetProcAddress(kernel32, "LoadLibraryW")),
                           remote_path, 20000, code)) {
        result = fail(L"Could not start a thread in the game.");
        keep = true;
    } else if (BYTE* base = find_module(pid, dll); base == nullptr) {
        result = {kInjectFailed, L"The game refused to load the client DLL. Antivirus may have blocked it."};
    } else if (!run_remote(process.get(), base + offset, nullptr, 90000, code)) {
        result = {kInjectFailed, L"The game did not answer in time."};
        keep = true;
    } else {
        result = {code, describe(code, pid)};
        keep = client_owns_dll(code);
        if (keep) {
            VirtualFreeEx(process.get(), remote_path, 0, MEM_RELEASE);
        } else {
            run_remote(process.get(), reinterpret_cast<void*>(GetProcAddress(kernel32, "FreeLibrary")), base, 5000, code);
        }
    }

    if (!keep) {
        if (remote_path) VirtualFreeEx(process.get(), remote_path, 0, MEM_RELEASE);
        DeleteFileW(dll.c_str());
    }
    return result;
}
