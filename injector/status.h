#pragma once

enum Status : unsigned long {
    kOk = 0,
    kNoJvm = 1,
    kJvmAccessFailed = 2,
    kNotMinecraft = 3,
    kUnsupportedNames = 4,
    kWrongVersion = 5,
    kAlreadyInjected = 6,
    kNotReady = 7,
    kQueued = 8,
    kJavaError = 9,
    kBadPayload = 10,
    kModInstalled = 11,
    kStartFailed = 12,
};

#define RES_PAYLOAD_DLL 100
#define RES_CLIENT_OFFICIAL 101
#define RES_CLIENT_INTERMEDIARY 102
#define RES_CLIENT_COMMON 103
#define RES_LOADER_CLASS 104
#define RES_LOADER_HANDLER 105
#define RES_LOADER_CONNECTION 106
#define RES_FONT_ATLAS 110
#define RES_ICON_INJECT 111
#define RES_ICON_GUIDE 112
#define RES_ICON_GAME 113
#define RES_ICON_CLOSE 114
