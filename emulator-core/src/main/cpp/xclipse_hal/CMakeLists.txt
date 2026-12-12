add_library(xclipse_hal STATIC
  xclipse_profile.cc
  xclipse_cpu_affinity.cc
  xclipse_telemetry.cc
)

target_compile_features(xclipse_hal PUBLIC cxx_std_20)
target_include_directories(xclipse_hal PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}")

if(ANDROID)
  target_link_libraries(xclipse_hal PUBLIC dl log)
endif()
