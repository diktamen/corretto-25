/*
 * Copyright (c) 2026, Diktamen. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * In-house addition, see inhouse/loadlibrarypointer/README.md.
 *
 * Windows implementation of NativeLibraryMemory.h on top of MemoryModulePP,
 * which is compiled into java.dll (make/modules/java.base/lib/CoreLibraries.gmk).
 */

#include <windows.h>
#include <stdio.h>
#include <stdlib.h>

#include "jvm.h"
#include "jni_util.h"
#include "NativeLibraryMemory.h"

/*
 * Declarations from MemoryModulePP. Loader.h declares these too, but is C++
 * only (it pulls in the phnt headers), so the C-linkage exports are declared
 * here by hand. This mirrors LoadDllMemoryApi.cpp's LoadLibraryMemoryExW and
 * FreeLibraryMemory, except that the NTSTATUS is kept for the error message:
 * RtlNtStatusToDosError reduces most of them to a handful of Win32 errors
 * that say little about what went wrong.
 */
typedef LONG NTSTATUS;
#define NT_SUCCESS(Status) ((Status) >= 0)

extern NTSTATUS NTAPI LdrLoadDllMemoryExW(HMODULE *BaseAddress, void **LdrEntry,
                                          DWORD dwFlags, void *BufferAddress,
                                          size_t Reserved, const wchar_t *DllName,
                                          const wchar_t *DllFullName);
extern NTSTATUS NTAPI LdrUnloadDllMemory(HMODULE BaseAddress);
extern ULONG NTAPI RtlNtStatusToDosError(LONG Status);

/* LOAD_FLAGS_* from MemoryModulePP's Loader.h */
#define LOAD_FLAGS_NOT_FAIL_IF_HANDLE_TLS 0x20000000
#define LOAD_FLAGS_USE_DLL_NAME           0x00040000

/* Describe the NTSTATUS a failed load returned: the system text for the Win32
 * error it maps to, with the library name filled in for the message's %1, plus
 * the status itself. */
static void describeStatus(NTSTATUS status, const char *name,
                           char *error_buf, size_t error_buf_len) {
    wchar_t *wmsg = NULL;
    char *msg = NULL;
    DWORD winError = RtlNtStatusToDosError(status);

    if (FormatMessageW(FORMAT_MESSAGE_FROM_SYSTEM | FORMAT_MESSAGE_IGNORE_INSERTS |
                           FORMAT_MESSAGE_ALLOCATE_BUFFER,
                       NULL, winError, 0, (LPWSTR)&wmsg, 0, NULL) > 0 && wmsg != NULL) {
        /* Drop the trailing newline FormatMessage adds */
        size_t len = wcslen(wmsg);
        while (len > 0 && (wmsg[len - 1] == L'\r' || wmsg[len - 1] == L'\n' || wmsg[len - 1] == L' ')) {
            wmsg[--len] = 0;
        }
        int size = WideCharToMultiByte(CP_UTF8, 0, wmsg, -1, NULL, 0, NULL, NULL);
        if (size > 0) {
            msg = (char *)malloc(size);
            if (msg != NULL) {
                WideCharToMultiByte(CP_UTF8, 0, wmsg, -1, msg, size, NULL, NULL);
            }
        }
    }
    if (wmsg != NULL) {
        LocalFree(wmsg);
    }
    if (msg != NULL) {
        /* "%1 is not a valid Win32 application": fill in the library name.
         * FormatMessage's own inserts take the string as ANSI, which loses
         * every other character of a UTF-16 name. */
        const char *insert = strstr(msg, "%1");
        if (insert != NULL) {
            size_t before = (size_t)(insert - msg);
            char *filled = (char *)malloc(strlen(msg) + strlen(name));
            if (filled != NULL) {
                memcpy(filled, msg, before);
                strcpy(filled + before, name);
                strcat(filled, insert + 2);
                free(msg);
                msg = filled;
            }
        }
    }
    snprintf(error_buf, error_buf_len, "%s (NTSTATUS 0x%08lX)",
             msg != NULL ? msg : "MemoryModulePP failed to map the image",
             (unsigned long)(ULONG)status);
    free(msg);
}

void *loadLibraryFromMemory(void *image, const char *name,
                            char *error_buf, size_t error_buf_len) {
    HMODULE handle = NULL;
    wchar_t *wname;
    NTSTATUS status;
    int size;

    size = MultiByteToWideChar(CP_UTF8, 0, name, -1, NULL, 0);
    if (size <= 0) {
        snprintf(error_buf, error_buf_len, "invalid library name");
        return NULL;
    }
    wname = (wchar_t *)malloc(size * sizeof(wchar_t));
    if (wname == NULL) {
        snprintf(error_buf, error_buf_len, "out of memory");
        return NULL;
    }
    MultiByteToWideChar(CP_UTF8, 0, name, -1, wname, size);

    /*
     * The module is registered under the given name (LOAD_FLAGS_USE_DLL_NAME
     * requires a base and a full name, which may be any strings).
     * MemoryModulePP links the module into the loader's module lists and its
     * name hash table, pinned: GetModuleHandle and LoadLibrary by name find
     * it, but the loader never counts or tears it down; unloadLibraryFromMemory
     * is the only thing that releases it.
     * LdrLoadDllMemoryExW initializes MemoryModulePP on first use; that runs
     * on this (Java) thread, never under the loader lock, as it would from
     * java.dll's DllMain.
     */
    status = LdrLoadDllMemoryExW(&handle, NULL,
                                 LOAD_FLAGS_USE_DLL_NAME | LOAD_FLAGS_NOT_FAIL_IF_HANDLE_TLS,
                                 image, 0, wname, wname);
    free(wname);
    if (!NT_SUCCESS(status)) {
        describeStatus(status, name, error_buf, error_buf_len);
        return NULL;
    }
    return handle;
}

void unloadLibraryFromMemory(void *handle) {
    NTSTATUS status = LdrUnloadDllMemory((HMODULE)handle);
    if (!NT_SUCCESS(status)) {
        jio_fprintf(stderr, "Failed to unload in-memory library at %p (NTSTATUS 0x%08lX)\n",
                    handle, (unsigned long)(ULONG)status);
    }
}
