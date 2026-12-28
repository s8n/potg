# The programs below are run as separate processes, but Android only installs files from an APK's
# library folder as executable if they are named lib*.so.
cmake_minimum_required(VERSION 3.22)
project(potg C CXX)
set(CMAKE_CXX_STANDARD 14)

# Third-party code, kept as released.
add_compile_options(-w)

function(add_filter name)
  add_executable(${name} ${ARGN})
  set_target_properties(${name} PROPERTIES PREFIX lib SUFFIX .so)
  if(ANDROID)
    set_target_properties(${name} PROPERTIES RUNTIME_OUTPUT_DIRECTORY ${CMAKE_LIBRARY_OUTPUT_DIRECTORY})
  endif()
endfunction()

file(GLOB gutenprint_sources ${CMAKE_CURRENT_SOURCE_DIR}/gutenprint/main/*.c)
add_filter(gutenprint_filter gutenprint_filter.c ${gutenprint_sources})
target_compile_definitions(gutenprint_filter PRIVATE HAVE_CONFIG_H)
target_include_directories(gutenprint_filter PRIVATE gutenprint gutenprint/include gutenprint/main)
target_link_libraries(gutenprint_filter m)

add_library(jbig STATIC foo2zjs/jbig.c foo2zjs/jbig_ar.c)
foreach(program foo2zjs foo2xqx foo2hp foo2lava foo2qpdl foo2slx foo2hiperc foo2hbpl2 foo2ddst)
  add_filter(${program} foo2zjs/${program}.c)
  target_link_libraries(${program} jbig m)
endforeach()

file(GLOB hpcups_sources ${CMAKE_CURRENT_SOURCE_DIR}/hpcups/*.cpp)
add_filter(hpcups_filter hpcups_filter.cpp ${hpcups_sources})
target_include_directories(hpcups_filter PRIVATE hpcups_include hpcups)
