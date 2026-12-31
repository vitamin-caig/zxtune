# Conventions

## Editing

DON'T use python/perl/bash for simple text files/sources editing, DO use `patch`/`edit` tools.

## Building

Use `make -C <path_to_makefile>` to build binary (or another target).

## Third-party components

At `3rdparty/`. Included files are ALWAYS referenced with the prefix (e.g.
`#include "3rdparty/vgm/emu/SoundEmu.h"`).

* DON'T read or change files unless explicitly asked
* DO preserve the existing file's style when modifying files
* DO match the style of adjacent files in the same subdirectory when adding new files
* DO minimize Conflict Score against the pinned upstream import: count +1 per contiguous
  block of inserted lines and +2 per deleted upstream line. A replacement counts as both.
  Prefer the lowest score among straightforward changes that meet the requirements.

## Forbidden intermediate directories

- `bin/`
- `lib/`
- `pkg/`
- `obj/`
- `Builds/`

* DON'T access unless explicitly asked.
* DON'T list or read files at the project root.
* Note: the Android build writes here at runtime: Gradle `buildDir` is redirected to
  `pkg/<module>` (`make/android/project.gradle`) and release artifacts go to
  `Builds/<version>/android`. These are generated outputs; don't hand-edit them or treat
  their appearance as an unsolicited change.

## C++ style

C++ source files extensions are `.cpp` and `.h`.

DO use full paths starting from repository root, `include/` or `src/` directories
DON'T use relative or local includes
DON'T use redundand namespace qualifiers unless required for disambiguation
DON'T use anonymous namespaces

Run `make/tools/clang-format -i <path_to_file>` from the repository root to enforce C++
style. Exit code 0 means success (reformatted or already clean). Non-zero means the
file could not be parsed; fix syntax and retry. If you cannot execute, follow the project's
clang-format:
- 4-space indent
- trailing braces
- MaxColumnWidth=100
- PointerAlignment=Left

and apply rules manually.

## Commentaries

Commentaries explain WHY code exists, not what it does.

Good examples:

```c++
// Some of the modules (e.g. Story Map.psc) references more ornaments than really stored
const std::size_t maxOrnaments = (ornamentsTableEnd - ornamentsTableStart) / sizeof(uint16_t);
```

```c++
case 3:
  // copyright/publisher really
  props.SetComment(Strings::SanitizeMultiline(tuneInfo.infoString(2)));
```

```c++
// If looped, do not allow fadein
// to avoid absolute silence
const auto part1 = doneLoops ? Preamp : Fading.GetFadein(Preamp, posAfter);
```

```c++
// do not add/add to 'success' error
if (e && *this)
```

```c++
// selection->currentIndex() does not work
// items are orderen by selection, not by position
QModelIndexList items = selection->selectedRows();
```

Bad examples:

```c++
// add text to set
auto text = templ.substr(textBegin, fieldBegin - textBegin);
FixedStrings.emplace_back(text);
```

```c++
// check if required to revert table
const bool doRevert = !id.empty() && *id.begin() == REVERT_TABLE_MARK;
```

## Refactoring

DON'T skip commentaries while moving blocks of code between or within files.
