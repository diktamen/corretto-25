# Loading a native library from memory: `System.loadLibraryPointer`

In-house addition to this JDK. **Not part of upstream OpenJDK** — expect to
re-apply parts of it on every upstream rebase (see [Merge surface](#merge-surface)).

## What it does

`System.loadLibraryPointer(long pointer, String name)` maps a native library
from its image in memory instead of from a file, and registers it with the
caller's class loader exactly as `System.load` does: `JNI_OnLoad` runs with
the caller's loader as its context, native methods bind to it, and it is
unloaded (`JNI_OnUnload` included) when that loader is reclaimed.

The point is to break a dependency loop. JNA's `jnidispatch` can load further
libraries from memory, because MemoryModulePP is linked into it — but
`jnidispatch` itself had to come from a file, since the JVM could only load
from files. With this the chain is Java → `java.dll` (MemoryModulePP) →
`jnidispatch` → more libraries, and none of them needs a file.

- `pointer` is the address of the library file's contents (the PE image). It
  only has to stay readable for the duration of the call; the library is
  mapped from a copy, so the caller releases it afterwards.
- `name` plays the role the canonical path plays for `System.load`: the
  library is registered under it, so one class loader may load a given name
  only once, and two class loaders may not share a name. A caller that loads
  more than one copy of the same library, as `System.load` does from distinct
  extracted files, must give each copy its own name.
- The method is `@Restricted` like `System.load`: callers need native access.

## How it works

`System.loadLibraryPointer` → `ClassLoader.loadLibraryPointer` →
`jdk.internal.loader.NativeLibraries.loadLibrary(fromClass, name, pointer)`.
`NativeLibraryImpl` remembers that the library came from memory so that
`unload` unmaps it instead of calling `FreeLibrary`.

In `NativeLibraries.c`, the `load` native maps the image through
`loadLibraryFromMemory` (new `NativeLibraryMemory_md.c`) instead of
`JVM_LoadLibrary`. Everything after that is unchanged: `JNI_OnLoad` is
invoked, the JNI version checked, and symbols found through
`JVM_FindLibraryEntry`, which is `GetProcAddress` on the handle and works for
a module mapped by MemoryModulePP. **HotSpot is not touched.**

`NativeLibraryMemory_md.c` calls MemoryModulePP's `LdrLoadDllMemoryExW` and
`LdrUnloadDllMemory` directly (they have C linkage), rather than the
`LoadLibraryMemoryExW` wrapper, so that a failed load can report the NTSTATUS
alongside the Win32 text; `RtlNtStatusToDosError` reduces most statuses to a
handful of uninformative errors.

MemoryModulePP is compiled into `java.dll` from the submodule
`src/java.base/windows/native/libmemorymodule`, pinned to a known-good
commit, with the defines its own static-library configuration uses:
`-D_LIB -D_MEMORY_MODULE` and no `_HAS_AUTO_INITIALIZE`. It therefore
initializes on first use, on the Java thread calling this, rather than from
`java.dll`'s `DllMain` under the loader lock. `java.dll` is linked as C++.
Two flags are specific to compiling it inside the JDK:

- `-U_WIN32_WINNT`: the JDK compiles for Windows 8 (`_WIN32_WINNT=0x0602`), and
  phnt takes that as "old SDK, define the structures it may be missing" —
  which a current SDK also defines. With the SDK's default version phnt leaves
  them alone.
- `DISABLED_WARNINGS_microsoft_Diagnostics.cpp := 5048`: MemoryModulePP's build
  stamp is `__DATE__ " " __TIME__`, which reproducible builds warn about. The
  warning is off for that file; making the stamp itself deterministic would be
  a MemoryModulePP change (take it from a define), not one here.

Windows only, x64 and arm64 — the submodule's two configurations. Elsewhere
`loadLibraryFromMemory` reports "not supported" and the call throws
`UnsatisfiedLinkError`.

## Known limitations, inherited from MemoryModulePP

**Name lookups find the module, but do not keep it alive.** MemoryModulePP
links the module into the loader's module lists and into `LdrpHashTable`,
pinned (`RtlInsertMemoryTableEntry` in `LdrEntry.cpp`):
`GetModuleHandle("name.dll")` and `LoadLibrary("name.dll")` find it, while
ntdll never counts or tears it down. `LdrUnloadDllMemory`, run when the class
loader is, is the only thing that releases it, so code that got at the library
by name and calls into it afterwards crashes; the VM binds native methods by
handle, which is unaffected. A dependency that the mapped library resolves by
name through the ordinary loader still has to come from a file or be loaded
beforehand, unless it was itself loaded from memory under that name.

**On arm64, a `pointer` that is not readable crashes the VM instead of throwing.**
MemoryModulePP validates the image inside `__try`
(`RtlIsValidImageBuffer` in `Utils.cpp`), which catches the access violation on
x64. On arm64 the violation reaches the VM's unhandled-exception filter
(reproduced with address 0x40; the unwind through the module mapped by
MemoryModulePP is where to look). Callers hand over memory they have just
written, so this is about robustness, not the normal path; it belongs with the
MemoryModulePP work, not here. An image that is readable but not a library
fails cleanly on both (`0xC000007B`).

**A DLL whose CRT expects the loader to initialize its GS cookie fast-fails.**
Windows components from newer servicing builds (seen with `version.dll`
10.0.26100.9818 and `msimg32.dll` 26100.9974 on build 26300) terminate the
process with `0xC0000409`, `FAST_FAIL_GS_COOKIE_INIT`, in their own
`_security_init_cookie` when mapped from memory: their CRT only validates the
cookie ntdll would have written through the load-config directory, and
MemoryModulePP runs the entry point without that step (MemoryModulePP's
STILL-OPEN-ISSUES.md §2). Images built with the ordinary CRT, which initialize
the cookie themselves, are unaffected.

## Merge surface

| File | Change |
|---|---|
| `src/java.base/share/classes/java/lang/System.java` | `loadLibraryPointer` |
| `src/java.base/share/classes/java/lang/ClassLoader.java` | `loadLibraryPointer` |
| `src/java.base/share/classes/jdk/internal/loader/NativeLibraries.java` | `pointer` on `NativeLibraryImpl`, `loadLibrary(fromClass, name, pointer)`, `load`/`unload` natives take the pointer / a `fromMemory` flag |
| `src/java.base/share/native/libjava/NativeLibraries.c` | `load`/`unload` route through `unloadLibrary`; `JNI` signatures extended |
| `src/java.base/share/native/libjava/NativeLibraryMemory.h` | new |
| `src/java.base/windows/native/libjava/NativeLibraryMemory_md.c` | new |
| `make/modules/java.base/lib/CoreLibraries.gmk` | `java.dll` compiles the submodule with `EXTRA_SRC`, links as C++ |
| `src/java.base/windows/native/libmemorymodule` | submodule `diktamen/MemoryModulePP` |
| `.github/workflows/build-windows.yml`, `.github/workflows/test.yml` | `actions/checkout` fetches submodules (the submodule is public; no extra token) |
| `test/jdk/java/lang/System/loadLibraryPointer/LoadLibraryPointer.java` | regression test |

`NativeLibraries.java` and `NativeLibraries.c` do change upstream, so expect
small conflicts there.

## What is intentionally not covered

- **Non-Windows platforms.** No loader-from-memory there; the call fails
  cleanly.
- **A `byte[]` overload.** The caller provides native memory. JNA already
  copies the image into native memory for its own in-memory loads and reuses
  that for this.
- **`Runtime.loadLibraryPointer`.** `System.loadLibrary` has a `Runtime`
  twin for historical reasons; this has no caller that would want one.

## Testing

`test/jdk/java/lang/System/loadLibraryPointer/LoadLibraryPointer.java` loads
`jli.dll` from memory under a chosen name, checks the name bookkeeping across
class loaders, and the error paths. The end-to-end check that motivated the
feature is JNA's: `jnidispatch` loaded from memory by this, then JNA loading
`testlib` from memory through it.

Both were run on an arm64 exploded image of this tree (`make exploded-image`,
boot JDK Corretto 25 x64) on 2026-12-08: the jtreg test by hand, and JNA's
`JnidispatchInMemoryTest`/`NativeLibraryInMemoryTest` plus the library-loading
suites on that JDK (63 tests). x64 is covered by CI (`windows-x64`).
