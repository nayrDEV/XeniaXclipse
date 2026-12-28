/**
 ******************************************************************************
 * Xenia : Xbox 360 Emulator Research Project                                 *
 ******************************************************************************
 * Copyright 2022 Ben Vanik. All rights reserved.                             *
 * Released under the BSD license - see LICENSE in the root for more details. *
 ******************************************************************************
 */

// texture_load_8bpb storing straight into the image
// (vulkan_texture_load_to_image) through its R8_UINT alias.
#define XE_TEXTURE_LOAD_8BPB_IMAGE 1
#include "texture_load_8bpb.xesli"
