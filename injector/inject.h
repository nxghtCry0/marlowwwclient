#pragma once
#include <windows.h>

#include <string>
#include <vector>

struct Result {
    DWORD code;
    std::wstring text;
};

struct Game {
    DWORD pid;
    std::wstring title;
    bool operator==(const Game& other) const { return pid == other.pid && title == other.title; }
};

std::vector<Game> find_games();
void remove_leftovers();
Result inject(DWORD pid);
