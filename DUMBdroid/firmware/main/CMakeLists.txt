idf_component_register(SRCS "main.c"
                       INCLUDE_DIRS "."
                       PRIV_INCLUDE_DIRS "${CMAKE_CURRENT_BINARY_DIR}")

# Generate build_time.h with current epoch at EVERY build (not just configure)
add_custom_target(generate_build_time
    COMMAND ${CMAKE_CURRENT_SOURCE_DIR}/gen_build_time.sh ${CMAKE_CURRENT_BINARY_DIR}/build_time.h
    COMMENT "Generating build timestamp"
)
add_dependencies(${COMPONENT_LIB} generate_build_time)
