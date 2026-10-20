# 64-bit ARM only for now: the codecs are an optimisation, so a device that
# does not find the library simply keeps the original file. Widen this (or drop
# it entirely) when the plugin ships to every ABI the app supports.
APP_ABI := arm64-v8a
APP_PLATFORM := android-24
APP_OPTIM := release
APP_STL := c++_static
