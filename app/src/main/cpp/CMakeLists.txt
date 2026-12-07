cmake_minimum_required(VERSION 3.22.1)

project("mantis-vector")

add_library(
        mantis-vector
        SHARED
        native_vector.cpp
        vector_engine.cpp
        svg_import.cpp
)

find_library(log-lib log)
find_library(graphics-lib jnigraphics)

target_link_libraries(
        mantis-vector
        ${log-lib}
        ${graphics-lib}
)
