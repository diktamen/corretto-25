/*
 * Copyright (c) 2026, Diktamen. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * In-house addition, see inhouse/loadlibrarypointer/README.md.
 *
 * Loading a native library from an image in memory, for
 * System::loadLibraryPointer. The image is the content of the library file as
 * it would be read from disk; the name identifies the library to the loader
 * (MemoryModulePP registers it under that name). Only Windows implements
 * this; elsewhere loading from memory fails with "not supported".
 */

#ifndef _NATIVE_LIBRARY_MEMORY_H
#define _NATIVE_LIBRARY_MEMORY_H

#include <stddef.h>

#ifdef _WIN32

/*
 * Map the library image at "image" (the PE file contents, which only needs to
 * be readable for the duration of the call) and return its handle, or NULL
 * with a description in error_buf. The name is UTF-8.
 */
void *loadLibraryFromMemory(void *image, const char *name,
                            char *error_buf, size_t error_buf_len);

/* Undo loadLibraryFromMemory for a handle it returned. */
void unloadLibraryFromMemory(void *handle);

#else /* !_WIN32 */

#include <stdio.h>

static inline void *loadLibraryFromMemory(void *image, const char *name,
                                          char *error_buf, size_t error_buf_len) {
    (void)image;
    (void)name;
    snprintf(error_buf, error_buf_len,
             "loading a native library from memory is not supported on this platform");
    return NULL;
}

static inline void unloadLibraryFromMemory(void *handle) {
    (void)handle;
}

#endif /* _WIN32 */

#endif /* _NATIVE_LIBRARY_MEMORY_H */
