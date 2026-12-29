#include "ui-bridge.h"

#include <SDL.h>
#include <cstdlib>
#include <iostream>
#include <memory>
#include <stdexcept>
#include <string>

#define NK_INCLUDE_FIXED_TYPES
#define NK_INCLUDE_STANDARD_IO
#define NK_INCLUDE_STANDARD_VARARGS
#define NK_INCLUDE_DEFAULT_ALLOCATOR
#define NK_INCLUDE_STANDARD_BOOL
#define NK_IMPLEMENTATION
#define NK_INCLUDE_FONT_BAKING
#define NK_INCLUDE_DEFAULT_FONT
#define NK_INCLUDE_SOFTWARE_FONT
#define NK_RAWFB_IMPLEMENTATION
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wsign-conversion"
#pragma clang diagnostic ignored "-Wcast-qual"
#pragma clang diagnostic ignored "-Wimplicit-int-float-conversion"
#pragma clang diagnostic ignored "-Wfloat-conversion"
#pragma clang diagnostic ignored "-Wformat-nonliteral"
#pragma clang diagnostic ignored "-Wunused-function"
#include "nuklear/nuklear.h"
#pragma clang diagnostic pop

// These renderer and input headers are supplied locally by the authorized
// Raspberry Pi SDK's framebuffer_qr_writer example; they are not vendored.
#include "nuklear_skia.h"
#include "nuklear_sdl.h"

namespace {
class SdlSession {
public:
    SdlSession()
    {
        if (SDL_Init(SDL_INIT_VIDEO) != 0)
            throw std::runtime_error(std::string("SDL video: ") + SDL_GetError());
    }
    ~SdlSession() { SDL_Quit(); }
    SdlSession(const SdlSession &) = delete;
    SdlSession &operator=(const SdlSession &) = delete;
};

const char *phaseLabel(ActronUiPhase state)
{
    switch (state) {
        case ACTRON_UI_IDLE: return "Idle";
        case ACTRON_UI_LOADING: return "Loading";
        case ACTRON_UI_DONE: return "Done";
    }
    throw std::runtime_error("Unknown Actron phase");
}

void send(ActronPiUi *machine, ActronUiAction action)
{
    ActronUiPhase received;
    if (actron_pi_ui_send(machine, action, &received) != 0)
        throw std::runtime_error("Actron action dispatch failed");
}

void draw(nk_context *ctx, ActronPiUi *machine, float width, float height)
{
    ActronUiPhase phase;
    if (actron_pi_ui_phase(machine, &phase) != 0)
        throw std::runtime_error("Actron phase read failed");
    if (nk_begin(ctx, "Actron StateChart", nk_rect(12, 12, width - 24, height - 24),
                 NK_WINDOW_BORDER | NK_WINDOW_TITLE)) {
        nk_layout_row_dynamic(ctx, 32, 1);
        nk_label(ctx, "KasperskyOS / Raspberry Pi 4B", NK_TEXT_LEFT);
        nk_layout_row_dynamic(ctx, 44, 1);
        nk_label(ctx, phaseLabel(phase), NK_TEXT_CENTERED);
        nk_layout_row_dynamic(ctx, 44, 3);
        if (nk_button_label(ctx, "Begin")) send(machine, ACTRON_UI_BEGIN);
        if (nk_button_label(ctx, "Finish")) send(machine, ACTRON_UI_FINISH);
        if (nk_button_label(ctx, "Reset")) send(machine, ACTRON_UI_RESET);
        nk_layout_row_dynamic(ctx, 30, 1);
        nk_label(ctx, "Invalid actions leave the machine unchanged.", NK_TEXT_LEFT);
    }
    nk_end(ctx);
}
}

int main()
try {
    ActronPiUi *raw = nullptr;
    if (actron_pi_ui_open(&raw) != 0) throw std::runtime_error("Actron runtime start failed");
    std::unique_ptr<ActronPiUi, decltype(&actron_pi_ui_close)> machine(raw, actron_pi_ui_close);
    SdlSession sdl;
    std::unique_ptr<SDL_Window, decltype(&SDL_DestroyWindow)> window(
        SDL_CreateWindow("Actron StateChart", SDL_WINDOWPOS_UNDEFINED, SDL_WINDOWPOS_UNDEFINED,
                         0, 0, SDL_WINDOW_FULLSCREEN), SDL_DestroyWindow);
    if (!window) throw std::runtime_error(std::string("SDL window: ") + SDL_GetError());
    SDL_Surface *surface = SDL_GetWindowSurface(window.get());
    if (!surface || !surface->pixels || !surface->format || surface->w <= 48 || surface->h <= 48 ||
        surface->pitch <= 0 || surface->format->BytesPerPixel != 4 ||
        surface->format->Rmask != 0x00ff0000U || surface->format->Gmask != 0x0000ff00U ||
        surface->format->Bmask != 0x000000ffU)
        throw std::runtime_error("Unsupported framebuffer surface");
    SkiaContext canvas(surface->pixels, static_cast<unsigned>(surface->w),
                       static_cast<unsigned>(surface->h), static_cast<unsigned>(surface->pitch),
                       kBGRA_8888_SkColorType);
    const void *pixels = surface->pixels;
    const int width = surface->w, height = surface->h, pitch = surface->pitch;
    bool running = true;
    while (running) {
        nk_input_begin(&canvas.ctx);
        SDL_Event event;
        while (SDL_PollEvent(&event)) {
            if (event.type == SDL_QUIT ||
                (event.type == SDL_KEYDOWN && event.key.keysym.sym == SDLK_ESCAPE)) {
                running = false;
            } else if (event.type == SDL_WINDOWEVENT && event.window.event == SDL_WINDOWEVENT_SIZE_CHANGED) {
                // Skia binds to these pixels; an initial notification is fine, but a
                // changed backing surface must not be used by the old renderer.
                SDL_Surface *updated = SDL_GetWindowSurface(window.get());
                if (updated != surface || !updated || updated->pixels != pixels ||
                    updated->w != width || updated->h != height || updated->pitch != pitch)
                    running = false;
            } else {
                NkSdlHandleEvent(&event, &canvas.ctx);
            }
        }
        nk_input_end(&canvas.ctx);
        if (!running) break;
        draw(&canvas.ctx, machine.get(), static_cast<float>(surface->w), static_cast<float>(surface->h));
        canvas.Render(nk_rgb(24, 31, 44));
        if (SDL_UpdateWindowSurface(window.get()) != 0)
            throw std::runtime_error(std::string("SDL update: ") + SDL_GetError());
        SDL_Delay(16);
    }
    if (actron_pi_ui_shutdown(machine.get()) != 0) throw std::runtime_error("Actron store close failed");
    return EXIT_SUCCESS;
} catch (const std::exception &error) {
    std::cerr << "Actron Pi UI: " << error.what() << '\n';
    return EXIT_FAILURE;
}
