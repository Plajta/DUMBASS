idf_component_register(SRCS "main.c"
                       INCLUDE_DIRS ".")

# Inject compile-time epoch seconds so ESP32 has approximately correct time
execute_process(COMMAND date +%s OUTPUT_VARIABLE EPOCH_SEC OUTPUT_STRIP_TRAILING_WHITESPACE)
target_compile_definitions(${COMPONENT_LIB} PRIVATE COMPILE_TIME_SEC=${EPOCH_SEC}LL)
