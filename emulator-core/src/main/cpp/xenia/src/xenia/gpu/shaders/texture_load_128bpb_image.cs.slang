/**
 ******************************************************************************
 * Xenia : Xbox 360 Emulator Research Project                                 *
 ******************************************************************************
 * Copyright 2022 Ben Vanik. All rights reserved.                             *
 * Released under the BSD license - see LICENSE in the root for more details. *
 ******************************************************************************
 */

// texture_load_128bpb storing straight into the image
// (vulkan_texture_load_to_image): one 16-byte guest block per texel of the
// R32G32B32A32_UINT view of the block-compressed image.
#define XE_TEXTURE_LOAD_128BPB_IMAGE 1
#include "texture_load_128bpb.xesli"
