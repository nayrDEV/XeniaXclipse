add_library(xenia-patcher STATIC)
xe_platform_sources(xenia-patcher ${CMAKE_CURRENT_SOURCE_DIR} RECURSIVE)
target_link_libraries(xenia-patcher PUBLIC xenia-base)
xe_target_defaults(xenia-patcher)

set(_xe_patches_dir "${PROJECT_SOURCE_DIR}/build/data_repos/game-patches/patches")
if(NOT EXISTS "${_xe_patches_dir}")
  get_filename_component(_xe_repo_patches_dir
      "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../../../../patches/xenia-canary/patches"
      REALPATH)
  if(EXISTS "${_xe_repo_patches_dir}")
    set(_xe_patches_dir "${_xe_repo_patches_dir}")
  endif()
endif()

xe_embed_compressed_bundle(xenia-patcher "${_xe_patches_dir}" patches)
