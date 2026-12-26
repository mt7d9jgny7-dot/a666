cmake_minimum_required(VERSION 3.22.1)

# 需要 C：供热签名内核 (hpa_core.c) 是纯 C，放到 C++ 编译器里编会丢掉 C 的隐式转换假设，
# 而且它的目的就是「小、无依赖、可逐字节对照验证」，用 C 编最稳。
project(a666guard CXX C)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_STANDARD 11)

add_library(a666guard SHARED
    a666_guard.cpp
    heating_pay_sign.cpp
    hpa_core.c
)

# 供热平台签名私钥包：构建期由 app/build.gradle.kts 生成到 src/main/cpp/generated/（.gitignore 已排除）。
# 没有本机 secrets 里的签名材料时（别人 clone 下来编译）这里补一个 0 长度 stub，
# 照样能编译链接，只是运行期供热查询会明确报「缺少供热签名私钥」。
set(A666_KEY_BLOB "${CMAKE_CURRENT_SOURCE_DIR}/generated/a666_key_blob.c")
if(NOT EXISTS "${A666_KEY_BLOB}")
    file(WRITE "${A666_KEY_BLOB}"
        "/* stub：本机没有供热私钥时自动生成，长度 0，签名调用会失败并给出明确文案 */\n"
        "const unsigned char a666_key_blob[1] = {0};\n"
        "const unsigned a666_key_blob_len = 0;\n")
endif()
target_sources(a666guard PRIVATE "${A666_KEY_BLOB}")

# 加固要点（D1）：
#  - hidden 可见性 + 逐函数分段：导出表只剩 JNI 那几个符号，其余全被裁掉、反汇编更难定位；
#  - gc-sections 丢掉一切没被引用的代码/数据（含反调试字符串表里没用到的项）；
#  - relro/now：GOT 只读、立即绑定，堵住 GOT 劫持；
#  - _FORTIFY_SOURCE=2：把 memcpy/strcpy 换成带边界检查的版本；
#  - -s：链接期去符号表，栈回溯只能看到地址。
target_compile_options(a666guard PRIVATE
    -O2
    -fvisibility=hidden
    -fvisibility-inlines-hidden
    -ffunction-sections
    -fdata-sections
    -fstack-protector-strong
    -D_FORTIFY_SOURCE=2
    -Wall
    -Wextra
    -Wno-unused-parameter
)

target_link_options(a666guard PRIVATE
    -Wl,--gc-sections
    -Wl,-z,relro
    -Wl,-z,now
    -Wl,-s
)

target_link_libraries(a666guard PRIVATE log)
