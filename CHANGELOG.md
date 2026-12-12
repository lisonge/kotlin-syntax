# What's Changed

## 0.0.13

- Updated the parser and formatter to Kotlin 2.5.0 syntax, including union types (`Value | Failure`) and error-safe access (`result|.name`). The ktfmt compatibility baseline remains 0.65.
- Added highlighting and Go to Definition for companion blocks and companion extensions. Cross-file navigation follows type aliases and prioritizes companion block members, visible extensions, then traditional companion object members.
- Improved highlighting for name-based destructuring. Go to Definition on the original property in `(val nick = name) = user` can now follow an explicit type or a simple constructor initializer.
- Fixed formatting that could remove an extension property import required by name-based destructuring, even when the local binding was unused.
