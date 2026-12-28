#include "inject.h"

#include <windowsx.h>
#include <objidl.h>
#include <shellapi.h>

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <memory>

namespace Gdiplus {
using std::max;
using std::min;
}
#include <gdiplus.h>

#include "glass.h"
#include "status.h"

namespace {

constexpr float kWidth = 326;
constexpr float kHeight = 190;
constexpr float kMargin = 17;
constexpr float kContentX = 57;
constexpr float kRowHeight = 25;
constexpr float kRowStep = 28.5f;
constexpr int kVisibleRows = 3;
constexpr UINT kInjectDone = WM_APP + 1;
constexpr UINT_PTR kRefreshTimer = 1;
constexpr UINT_PTR kFrameTimer = 2;

enum Control { kInjectPage, kGuidePage, kClose, kMinimize, kInject, kFirstRow, kControls = kFirstRow + kVisibleRows };

struct Ui {
    HWND window = nullptr;
    float scale = 1;
    std::vector<Game> games;
    size_t selected = 0;
    size_t scroll = 0;
    int page = kInjectPage;
    int hovered = -1;
    int pressed = -1;
    bool busy = false;
    DWORD code = kOk;
    bool finished = false;
    std::wstring status;
    float hover[kControls] = {};
    float page_position = 0;
    ULONGLONG last_frame = 0;
    Mask inject_icon, guide_icon, game_icon, close_icon;
} ui;

const Box kPanel{0, 0, kWidth, kHeight};
const Box kRail{9, 9, 36, kHeight - 18};
const Box kInjectButton{kWidth - 14 - 74, kHeight - 14 - 24, 74, 24};

Box control_box(int control) {
    switch (control) {
        case kInjectPage: return {13, 18, 28, 26};
        case kGuidePage: return {13, 49, 28, 26};
        case kClose: return {13, kHeight - 41, 28, 26};
        case kMinimize: return {kWidth - 14 - 20, 16, 20, 16};
        case kInject: return kInjectButton;
        default: {
            const auto row = static_cast<float>(control - kFirstRow);
            return {kContentX, 56 + row * kRowStep, kWidth - 14 - kContentX, kRowHeight};
        }
    }
}

bool usable(int control) {
    if (control == kInject) return ui.page == kInjectPage && !ui.games.empty() && !ui.busy;
    if (control < kFirstRow) return true;
    return ui.page == kInjectPage && !ui.busy && ui.scroll + control - kFirstRow < ui.games.size();
}

int control_at(float x, float y) {
    for (int i = 0; i < kControls; ++i) {
        if (usable(i) && control_box(i).contains(x, y)) return i;
    }
    return -1;
}

Gradient pearl(float accent) {
    return {rgb(0xFFFFFF), mix(rgb(0xF5F9FF), rgb(kAccent), accent * 0.35f), rgb(0xD8D0C7),
            mix(rgb(0xD6CFC8), rgb(kSecondary), accent)};
}

Gradient mist() {
    return {rgb(0xEDE9E3), rgb(0xE4ECF5), rgb(0xA49C93), rgb(0x97A4B3)};
}

Color status_color() {
    if (ui.busy) return rgb(kAccent);
    if (ui.finished) {
        const bool good = ui.code == kOk || ui.code == kQueued || ui.code == kAlreadyInjected;
        return rgb(good ? kGreen : kPink);
    }
    return ui.games.empty() ? rgb(0x8C94A0) : rgb(kGreen);
}

void draw_rail(Canvas& canvas) {
    canvas.fill(kRail, 12, white(32), white(17));
    canvas.border(kRail, 12, 0.6f, white(42), white(18));
    const Box pill{kRail.x + 5, 19 + ui.page_position * 31, kRail.w - 10, 24};
    canvas.card(pill, 11, 0.9f, 0.3f);

    const auto draw = [&](int control, const Mask& mask, float active) {
        const Box box = control_box(control);
        const float hover = ui.hover[control];
        const float size = 12.5f + 0.8f * std::max(hover, active * 0.5f);
        const Box place{box.x + (box.w - size) / 2, box.y + (box.h - size) / 2, size, size};
        const Color plain = white(168 + 87 * std::max(active, hover * 0.7f));
        canvas.icon(mask, place, solid(mix(plain, rgb(kAccent), active * 0.35f)));
    };
    draw(kInjectPage, ui.inject_icon, 1 - ui.page_position);
    draw(kGuidePage, ui.guide_icon, ui.page_position);

    const Box close = control_box(kClose);
    const float hover = ui.hover[kClose];
    canvas.fill({close.x + 2, close.y + 1, close.w - 4, close.h - 2}, 11, rgb(0xFF827A, 0.22f * hover),
                rgb(0xFF827A, 0.12f * hover));
    const Box power{close.x + 8, close.y + 7, 12, 12};
    canvas.icon(ui.close_icon, power, solid(mix(white(168), rgb(0xFF9B94), hover)));
}

void draw_header(Canvas& canvas) {
    canvas.text(L"Marlow Client", kContentX, 16, 12.5f, Weight::kSemibold, pearl(0.6f));
    const wchar_t* subtitle = ui.page == kInjectPage ? L"Injector for Minecraft 1.21.11" : L"How to use it";
    canvas.text(subtitle, kContentX, 33, 7.2f, Weight::kMedium, fade(mist(), 0.86f));
    const Box box = control_box(kMinimize);
    canvas.card(box, 8, 0, ui.hover[kMinimize]);
    canvas.fill({box.x + 6, box.y + 7.4f, 8, 1.3f}, 0.65f, white(210), white(210));
}

void draw_games(Canvas& canvas) {
    if (ui.games.empty()) {
        const Box box = control_box(kFirstRow);
        canvas.card(box, 9, 0, 0);
        canvas.icon(ui.game_icon, {box.x + 8, box.y + 7, 11, 11}, solid(white(120)));
        canvas.text(L"Waiting for Minecraft...", box.x + 26, box.y + 8.6f, 7.8f, Weight::kMedium, fade(mist(), 0.86f));
        return;
    }
    for (int i = 0; i < kVisibleRows && ui.scroll + i < ui.games.size(); ++i) {
        const size_t index = ui.scroll + i;
        const Game& game = ui.games[index];
        const Box box = control_box(kFirstRow + i);
        const float active = index == ui.selected ? 1.0f : 0.0f;
        const float hover = ui.hover[kFirstRow + i];
        canvas.card(box, 9, active, hover);
        canvas.icon(ui.game_icon, {box.x + 8, box.y + 7, 11, 11}, solid(mix(white(190), rgb(kAccent), active * 0.6f)));
        const std::wstring pid = L"pid " + std::to_wstring(game.pid);
        const float pid_width = text_width(pid, 6.6f, Weight::kMedium);
        const float pid_x = box.x + box.w - 10 - pid_width;
        canvas.text(pid, pid_x, box.y + 9.2f, 6.6f, Weight::kMedium, fade(mist(), 0.76f));
        const std::wstring title = shorten(game.title, pid_x - box.x - 34, 7.8f, Weight::kSemibold);
        canvas.text(title, box.x + 26, box.y + 8.6f, 7.8f, Weight::kSemibold, mix(mist(), pearl(0.34f), std::max(active, hover)));
    }
}

void draw_inject_page(Canvas& canvas) {
    draw_games(canvas);
    const float text_x = kContentX + 10;
    const auto lines = wrap(ui.status, kInjectButton.x - 12 - text_x, 6.9f, Weight::kMedium);
    const float line_height = 8.8f;
    const float middle = kInjectButton.y + kInjectButton.h / 2;
    float y = std::min(middle, kHeight - 11 - lines.size() * line_height / 2) - lines.size() * line_height / 2 + 1;
    const Box dot{kContentX + 1, y + 1.4f, 4, 4};
    canvas.shadow(dot, 2, 4, mix(status_color(), rgb(0, 0), 0.45f));
    canvas.fill(dot, 2, status_color(), status_color());
    for (const std::wstring& line : lines) {
        canvas.text(line, text_x, y, 6.9f, Weight::kMedium, mist());
        y += line_height;
    }

    const bool enabled = usable(kInject);
    const float hover = ui.hover[kInject];
    const Box box = kInjectButton;
    if (enabled) {
        canvas.shadow(box, 11, 7, rgb(kAccent, 0.22f + 0.16f * hover));
        const float dim = ui.pressed == kInject ? 0.18f : 0.0f;
        canvas.fill(box, 11, mix(mix(rgb(kAccent), rgb(0xFFFFFF), 0.10f * hover), rgb(0), dim),
                    mix(mix(rgb(kAccent), rgb(kSecondary), 0.55f), rgb(0), dim));
        canvas.border(box, 11, 0.6f, white(120 + 50 * hover), white(40));
    } else {
        canvas.card(box, 11, 0, 0);
    }
    const std::wstring label = ui.busy ? L"Injecting..." : L"Inject";
    const float label_x = box.x + (box.w - text_width(label, 8.4f, Weight::kSemibold)) / 2;
    canvas.text(label, label_x, box.y + 7.8f, 8.4f, Weight::kSemibold, enabled ? solid(rgb(0xFFFFFF)) : fade(mist(), 0.6f));
}

void draw_guide_page(Canvas& canvas) {
    const wchar_t* rows[][2] = {
        {L"Open the menu", L"Press Right Shift in game."},
        {L"Take it out again", L"Turn on SelfDestruct in the Misc category."},
        {L"What it works with", L"Vanilla or Fabric 1.21.11, without the Marlow mod."},
        {L"When to inject", L"On the title screen or in a world, not while loading."},
    };
    float y = 52;
    for (const auto& row : rows) {
        const Box box{kContentX, y, kWidth - 14 - kContentX, 28};
        canvas.card(box, 9, 0, 0);
        canvas.text(row[0], box.x + 10, box.y + 5.4f, 7.6f, Weight::kSemibold, pearl(0.34f));
        canvas.text(row[1], box.x + 10, box.y + 15.8f, 6.8f, Weight::kMedium, fade(mist(), 0.9f));
        y += 31.5f;
    }
}

void render() {
    const int width = static_cast<int>(std::ceil((kWidth + 2 * kMargin) * ui.scale));
    const int height = static_cast<int>(std::ceil((kHeight + 2 * kMargin) * ui.scale));
    Canvas canvas(width, height, ui.scale, kMargin);
    canvas.shadow({0, 2, kWidth, kHeight}, 17, 15, rgb(0x050506, 110 / 255.0f));
    canvas.fill(kPanel, 17, rgb(0x544F49, 246 / 255.0f), rgb(0x35312D, 250 / 255.0f));
    canvas.border(kPanel, 17, 0.7f, white(74), white(24));
    draw_rail(canvas);
    draw_header(canvas);
    if (ui.page == kInjectPage) {
        draw_inject_page(canvas);
    } else {
        draw_guide_page(canvas);
    }

    BITMAPINFO info{};
    info.bmiHeader.biSize = sizeof(info.bmiHeader);
    info.bmiHeader.biWidth = width;
    info.bmiHeader.biHeight = -height;
    info.bmiHeader.biPlanes = 1;
    info.bmiHeader.biBitCount = 32;
    void* bits = nullptr;
    HDC screen = GetDC(nullptr);
    HDC memory = CreateCompatibleDC(screen);
    HBITMAP bitmap = CreateDIBSection(memory, &info, DIB_RGB_COLORS, &bits, nullptr, 0);
    if (bitmap != nullptr) {
        const auto& pixels = canvas.pixels();
        std::copy(pixels.begin(), pixels.end(), static_cast<uint32_t*>(bits));
        HGDIOBJ old = SelectObject(memory, bitmap);
        SIZE size{width, height};
        POINT origin{0, 0};
        BLENDFUNCTION blend{AC_SRC_OVER, 0, 255, AC_SRC_ALPHA};
        UpdateLayeredWindow(ui.window, screen, nullptr, &size, memory, &origin, 0, &blend, ULW_ALPHA);
        SelectObject(memory, old);
        DeleteObject(bitmap);
    }
    DeleteDC(memory);
    ReleaseDC(nullptr, screen);
}

bool approach(float& value, float target, float step) {
    if (std::fabs(target - value) < 0.004f) {
        value = target;
        return false;
    }
    value += (target - value) * step;
    return true;
}

void frame() {
    const ULONGLONG now = GetTickCount64();
    const float elapsed = std::min(0.05f, static_cast<float>(now - ui.last_frame) / 1000.0f);
    ui.last_frame = now;
    const float step = 1 - std::exp(-16 * elapsed);
    bool moving = approach(ui.page_position, ui.page == kInjectPage ? 0.0f : 1.0f, step);
    for (int i = 0; i < kControls; ++i) {
        moving = approach(ui.hover[i], i == ui.hovered ? 1.0f : 0.0f, step) || moving;
    }
    if (!moving) KillTimer(ui.window, kFrameTimer);
    render();
}

void animate() {
    ui.last_frame = GetTickCount64();
    SetTimer(ui.window, kFrameTimer, 15, nullptr);
    render();
}

void show_selected() {
    const size_t last = ui.games.size() > kVisibleRows ? ui.games.size() - kVisibleRows : 0;
    if (ui.selected < ui.scroll) ui.scroll = ui.selected;
    if (ui.selected >= ui.scroll + kVisibleRows) ui.scroll = ui.selected - kVisibleRows + 1;
    ui.scroll = std::min(ui.scroll, last);
}

void refresh_games(bool first) {
    if (ui.busy) return;
    std::vector<Game> games = find_games();
    if (!first && games == ui.games) return;
    const DWORD old_pid = ui.selected < ui.games.size() ? ui.games[ui.selected].pid : 0;
    const bool had_games = !ui.games.empty();
    ui.games = std::move(games);
    ui.selected = 0;
    for (size_t i = 0; i < ui.games.size(); ++i) {
        if (ui.games[i].pid == old_pid) ui.selected = i;
    }
    show_selected();
    if (first || had_games == ui.games.empty()) {
        ui.finished = false;
        ui.status = ui.games.empty() ? L"Start Minecraft 1.21.11, vanilla or Fabric." : L"Ready to inject.";
    }
    render();
}

DWORD WINAPI inject_worker(LPVOID pid) {
    auto result = std::make_unique<Result>(inject(static_cast<DWORD>(reinterpret_cast<ULONG_PTR>(pid))));
    if (PostMessageW(ui.window, kInjectDone, 0, reinterpret_cast<LPARAM>(result.get()))) result.release();
    return 0;
}

void start_inject() {
    if (!usable(kInject)) return;
    const ULONG_PTR pid = ui.games[ui.selected].pid;
    HANDLE thread = CreateThread(nullptr, 0, inject_worker, reinterpret_cast<LPVOID>(pid), 0, nullptr);
    if (thread == nullptr) return;
    CloseHandle(thread);
    ui.busy = true;
    ui.finished = false;
    ui.hovered = -1;
    ui.status = L"Injecting. The game may pause for a moment.";
    animate();
}

void use(int control) {
    switch (control) {
        case kInjectPage:
        case kGuidePage: ui.page = control; break;
        case kClose: PostMessageW(ui.window, WM_CLOSE, 0, 0); return;
        case kMinimize: ShowWindow(ui.window, SW_MINIMIZE); return;
        case kInject: start_inject(); return;
        default: ui.selected = ui.scroll + control - kFirstRow;
    }
    animate();
}

void key(WPARAM code) {
    if (code == VK_ESCAPE) use(kClose);
    if (code == VK_TAB) use(ui.page == kInjectPage ? kGuidePage : kInjectPage);
    if (code == VK_RETURN) start_inject();
    if (ui.busy || ui.page != kInjectPage) return;
    if (code == VK_UP && ui.selected > 0) --ui.selected;
    if (code == VK_DOWN && ui.selected + 1 < ui.games.size()) ++ui.selected;
    show_selected();
    render();
}

void hover(int control) {
    if (control == ui.hovered) return;
    ui.hovered = control;
    animate();
}

LRESULT CALLBACK window_proc(HWND window, UINT message, WPARAM wparam, LPARAM lparam) {
    const float x = static_cast<float>(GET_X_LPARAM(lparam)) / ui.scale - kMargin;
    const float y = static_cast<float>(GET_Y_LPARAM(lparam)) / ui.scale - kMargin;
    switch (message) {
        case WM_TIMER:
            if (wparam == kRefreshTimer) refresh_games(false);
            if (wparam == kFrameTimer) frame();
            return 0;
        case WM_MOUSEMOVE: {
            TRACKMOUSEEVENT track{sizeof(track), TME_LEAVE, window, 0};
            TrackMouseEvent(&track);
            hover(control_at(x, y));
            return 0;
        }
        case WM_MOUSELEAVE:
            hover(-1);
            return 0;
        case WM_LBUTTONDOWN:
            ui.pressed = control_at(x, y);
            if (ui.pressed < 0) {
                ReleaseCapture();
                SendMessageW(window, WM_NCLBUTTONDOWN, HTCAPTION, 0);
            } else {
                SetCapture(window);
                render();
            }
            return 0;
        case WM_LBUTTONUP: {
            const int pressed = ui.pressed;
            ui.pressed = -1;
            ReleaseCapture();
            if (pressed >= 0 && pressed == control_at(x, y)) {
                use(pressed);
            } else {
                render();
            }
            return 0;
        }
        case WM_MOUSEWHEEL:
            if (GET_WHEEL_DELTA_WPARAM(wparam) > 0 && ui.scroll > 0) --ui.scroll;
            if (GET_WHEEL_DELTA_WPARAM(wparam) < 0 && ui.scroll + kVisibleRows < ui.games.size()) ++ui.scroll;
            render();
            return 0;
        case WM_KEYDOWN:
            key(wparam);
            return 0;
        case kInjectDone: {
            std::unique_ptr<Result> result(reinterpret_cast<Result*>(lparam));
            ui.busy = false;
            ui.finished = true;
            ui.code = result->code;
            ui.status = result->text;
            render();
            return 0;
        }
        case WM_DESTROY:
            PostQuitMessage(0);
            return 0;
    }
    return DefWindowProcW(window, message, wparam, lparam);
}

int run_window(HINSTANCE instance) {
    ULONG_PTR token = 0;
    Gdiplus::GdiplusStartupInput input;
    Gdiplus::GdiplusStartup(&token, &input, nullptr);
    ui.inject_icon = load_mask(RES_ICON_INJECT);
    ui.guide_icon = load_mask(RES_ICON_GUIDE);
    ui.game_icon = load_mask(RES_ICON_GAME);
    ui.close_icon = load_mask(RES_ICON_CLOSE);

    ui.scale = 1.6f * static_cast<float>(GetDpiForSystem()) / 96.0f;
    const int width = static_cast<int>(std::ceil((kWidth + 2 * kMargin) * ui.scale));
    const int height = static_cast<int>(std::ceil((kHeight + 2 * kMargin) * ui.scale));

    WNDCLASSW cls{};
    cls.lpfnWndProc = window_proc;
    cls.hInstance = instance;
    cls.hCursor = LoadCursorW(nullptr, MAKEINTRESOURCEW(32512));
    cls.lpszClassName = L"MarlowInjector";
    RegisterClassW(&cls);
    ui.window = CreateWindowExW(WS_EX_LAYERED | WS_EX_APPWINDOW, cls.lpszClassName, L"Marlow Client",
                                WS_POPUP | WS_SYSMENU | WS_MINIMIZEBOX, (GetSystemMetrics(SM_CXSCREEN) - width) / 2,
                                (GetSystemMetrics(SM_CYSCREEN) - height) / 2, width, height, nullptr, nullptr, instance,
                                nullptr);
    refresh_games(true);
    SetTimer(ui.window, kRefreshTimer, 1000, nullptr);
    ShowWindow(ui.window, SW_SHOWNORMAL);

    MSG message;
    while (GetMessageW(&message, nullptr, 0, 0) > 0) {
        TranslateMessage(&message);
        DispatchMessageW(&message);
    }
    return 0;
}

}

int WINAPI wWinMain(HINSTANCE instance, HINSTANCE, PWSTR, int) {
    remove_leftovers();
    int count = 0;
    LPWSTR* arguments = CommandLineToArgvW(GetCommandLineW(), &count);
    if (count == 3 && !wcscmp(arguments[1], L"--pid")) {
        const Result result = inject(wcstoul(arguments[2], nullptr, 10));
        return static_cast<int>(result.code);
    }
    return run_window(instance);
}
