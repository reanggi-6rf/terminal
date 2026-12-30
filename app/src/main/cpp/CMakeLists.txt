cmake_minimum_required(VERSION 3.22.1)
project(akbar_pty C)

add_library(akbar_pty SHARED akbar_pty.c)

target_compile_options(akbar_pty PRIVATE -Wall -Wextra -O2 -D_GNU_SOURCE)

find_library(log-lib log)
if(ANDROID)
  target_link_libraries(akbar_pty ${log-lib})
else()
  target_link_libraries(akbar_pty util pthread)
endif()
