/*
 * Vulkan で画面に出す（設定で OpenGL と選べる。既定は Vulkan、使えない端末では自動で OpenGL）
 *
 *   ゲームの絵（ソフトウェアで描いた 256×256 の中の部分）を GPU に送り、OpenGL と同じシェーダー
 *   （tools/make_vk_shaders.py で SPIR-V にしたもの）で拡大して出す。
 *   ・送る絵は「GPU からも見えるメモリー」に直接書き、コピーの手間を省く（画像を 2 枚交互に使う）
 *   ・待たずに出せる方式（MAILBOX）を優先。画面同期モードでは FIFO（切り替わりを待つ）
 *   ・同時に描くのは 1 枚だけ（先に描きためないので、入力から表示までが短い）
 *
 * mgba_jni.c から #include される（GL の部分のすぐあと）。
 */
#ifndef VULKAN_C_INCLUDED
#define VULKAN_C_INCLUDED

#if (defined(__ANDROID__) && defined(USE_VULKAN)) || defined(VK_HOSTTEST)
#ifdef VK_HOSTTEST
/* パソコンで試すとき：画面の代わりに「画面なし」の Vulkan の出口を使う（SwiftShader） */
#include <vulkan/vulkan.h>
typedef struct ANativeWindow ANativeWindow;
static uint32_t vkTestW = 720, vkTestH = 480;
static int32_t vkTestWinW(ANativeWindow* w) { (void) w; return (int32_t) vkTestW; }
static int32_t vkTestWinH(ANativeWindow* w) { (void) w; return (int32_t) vkTestH; }
#define ANativeWindow_getWidth vkTestWinW
#define ANativeWindow_getHeight vkTestWinH
#define setWindowFrameRate(w) ((void) (w))
static uint32_t vkLastIndex = 0;
#else
#define VK_USE_PLATFORM_ANDROID_KHR
#include <vulkan/vulkan.h>
#endif
#include "vk_shaders.h"
#ifndef TEX_W
#define TEX_W 256
#define TEX_H 256
#endif

#define VK_MAX_IMAGES 6

struct VkPush {
	float uvMax[2], texSize[2], scale[2], maxUv[2];
	float sharp, blend, fx, color;
	float one, pad[3]; /* 前に明るさを入れていた所（作り済みのシェーダーの並びに合わせて、いつも 1） */
};

static bool vkWanted = true;       /* 設定：Vulkan を使う */
static int vkPresentPref = 0;      /* 設定：出し方。0 = 自動、1 = MAILBOX、2 = FIFO_LATEST_READY、3 = FIFO、4 = IMMEDIATE */
static bool vkHasFifoLatest = false; /* VK_EXT_present_mode_fifo_latest_ready が使える */
static bool vkWantPresentWait = false; /* 設定：画面に出たのを確かめてから次の絵を作る（present_wait） */
static bool vkHasPresentWait = false;
static bool vkInstApi11 = false;
static uint64_t vkWaitId = 0;          /* present_id で付けた番号 */
/* 第27弾：VK_EXT_swapchain_maintenance1（出した絵を画面側が受け取ったら知らせる印） */
static bool vkWantPresentFence = true;  /* 設定 */
static bool vkInstSurfMaint = false;    /* インスタンスに surface_maintenance1 を入れた */
static bool vkInstCaps2 = false;        /* インスタンスに get_surface_capabilities2 を入れた */
static bool vkHasPresentFence = false;
static VkFence vkPresFence[2] = { VK_NULL_HANDLE, VK_NULL_HANDLE };
static bool vkPresFenceUsed[2] = { false, false };
static int vkPresFenceCur = 0;
/* 第27弾：パイプラインキャッシュをファイルに残す（2 回目からの起動を速く） */
static char vkCachePath[512] = "";
static VkPipelineCache vkCache = VK_NULL_HANDLE;
static atomic_int vkCacheLoaded = 0; /* 読めたキャッシュのバイト数（テスト用） */
#ifdef VK_KHR_present_wait
static PFN_vkWaitForPresentKHR vkWaitForPresentFn = NULL;
#endif
/* 古い NDK の Vulkan のヘッダーにはないので、自分で決める（値は Vulkan の決まりと同じ） */
#ifndef VK_EXT_present_mode_fifo_latest_ready
#define VK_PRESENT_MODE_FIFO_LATEST_READY_EXT ((VkPresentModeKHR) 1000361000)
#define VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_MODE_FIFO_LATEST_READY_FEATURES_EXT ((VkStructureType) 1000361000)
typedef struct VkPhysicalDevicePresentModeFifoLatestReadyFeaturesEXT {
	VkStructureType sType;
	void* pNext;
	VkBool32 presentModeFifoLatestReady;
} VkPhysicalDevicePresentModeFifoLatestReadyFeaturesEXT;
#endif
static bool vkActive = false;      /* 今 Vulkan で出している */
static bool vkBroken = false;      /* 一度失敗した：この起動中は OpenGL にする */
static VkInstance vkInst = VK_NULL_HANDLE;
static VkPhysicalDevice vkPhys = VK_NULL_HANDLE;
static VkDevice vkDev = VK_NULL_HANDLE;
static VkQueue vkQueue = VK_NULL_HANDLE;
static uint32_t vkQueueFamily = 0;
static VkSurfaceKHR vkSurf = VK_NULL_HANDLE;
static VkSwapchainKHR vkSwap = VK_NULL_HANDLE;
static VkFormat vkSwapFormat;
static VkExtent2D vkExtent;
static uint32_t vkImageCount = 0;
static VkImage vkSwapImages[VK_MAX_IMAGES];
static VkImageView vkSwapViews[VK_MAX_IMAGES];
static VkFramebuffer vkFbs[VK_MAX_IMAGES];
static VkRenderPass vkPass = VK_NULL_HANDLE;
static VkPipelineLayout vkLayout = VK_NULL_HANDLE;
static VkPipeline vkPipe = VK_NULL_HANDLE;
static VkDescriptorSetLayout vkSetLayout = VK_NULL_HANDLE;
static VkDescriptorPool vkPool = VK_NULL_HANDLE;
static VkDescriptorSet vkSets[2][2]; /* [今の絵の番号][0 = ドット・1 = なめらか] */
static VkSampler vkSamplers[2];
static VkImage vkTex[2];
static VkDeviceMemory vkTexMem[2];
static VkImageView vkTexView[2];
static void* vkTexMap[2];
static VkDeviceSize vkTexRowPitch[2];
static bool vkTexReady[2];
static int vkCur = 0;
static VkCommandPool vkCmdPool = VK_NULL_HANDLE;
static VkCommandBuffer vkCmd = VK_NULL_HANDLE;
static VkFence vkFence = VK_NULL_HANDLE;
static VkSemaphore vkAcquired = VK_NULL_HANDLE, vkRendered = VK_NULL_HANDLE;
static ANativeWindow* vkWindow = NULL;
static bool vkSwapDirty = false;
/* フロントバッファ（共有の 1 枚：VK_KHR_shared_presentable_image）。画面に出ている 1 枚へ直接描く */
#define VK_PRESENT_MODE_SHARED_DEMAND_REFRESH_X ((VkPresentModeKHR) 1000111000)
#define VK_IMAGE_LAYOUT_SHARED_PRESENT_X ((VkImageLayout) 1000111000)
static bool vkHasShared = false;     /* 端末が対応していて、拡張を入れた */
static bool vkSharedMode = false;    /* 今の画面はフロントバッファ */
static bool vkSharedAcquired = false;
static VkRenderPass vkPassShared = VK_NULL_HANDLE;
static bool vkHasIncr = false;       /* 変わった所だけ知らせる（VK_KHR_incremental_present） */
static struct DamageState vkDamage;
/* 新しい「出す時刻」の拡張（VK_EXT_present_timing）。決めた時刻に出してもらい、実際に光った時刻も教えてもらう */
#ifdef VK_EXT_present_timing
static bool vkHasPt = false;         /* 拡張を入れた */
static bool vkPtOn = false;          /* 今の画面で使える */
static uint64_t vkPtDomain = 0;      /* CLOCK_MONOTONIC の時計の番号 */
static VkPresentStageFlagsEXT vkPtStage = 0;
static uint64_t vkPtId = 0;
static PFN_vkSetSwapchainPresentTimingQueueSizeEXT vkPtQueueSize = NULL;
static PFN_vkGetSwapchainTimeDomainPropertiesEXT vkPtDomains = NULL;
static PFN_vkGetPastPresentationTimingEXT vkPtPast = NULL;
#endif

static void vkDestroySwapchain(void) {
	vkWaitId = 0; /* 作り直した画面では番号を数え直す */
	if (vkDev) vkDeviceWaitIdle(vkDev);
	for (int i = 0; i < 2; ++i) {
		if (vkPresFenceUsed[i] && vkPresFence[i]) vkWaitForFences(vkDev, 1, &vkPresFence[i], VK_TRUE, 100000000ULL);
		vkPresFenceUsed[i] = false;
	}
	for (uint32_t i = 0; i < vkImageCount; ++i) {
		if (vkFbs[i]) vkDestroyFramebuffer(vkDev, vkFbs[i], NULL);
		if (vkSwapViews[i]) vkDestroyImageView(vkDev, vkSwapViews[i], NULL);
		vkFbs[i] = VK_NULL_HANDLE;
		vkSwapViews[i] = VK_NULL_HANDLE;
	}
	vkImageCount = 0;
	vkSharedMode = false;
	vkSharedAcquired = false;
	damageReset(&vkDamage);
	if (vkSwap) vkDestroySwapchainKHR(vkDev, vkSwap, NULL);
	vkSwap = VK_NULL_HANDLE;
}

static bool vkCreateSwapchainNow(void) {
	VkSurfaceCapabilitiesKHR caps;
	if (vkGetPhysicalDeviceSurfaceCapabilitiesKHR(vkPhys, vkSurf, &caps) != VK_SUCCESS) return false;
	vkExtent = caps.currentExtent;
	if (vkExtent.width == 0xFFFFFFFFu || vkExtent.width == 0) {
		vkExtent.width = (uint32_t) ANativeWindow_getWidth(vkWindow);
		vkExtent.height = (uint32_t) ANativeWindow_getHeight(vkWindow);
	}
	if (!vkExtent.width || !vkExtent.height) return false;

	/* 待たずに出せる方式を選ぶ（画面同期モードのときは切り替わりを待つ FIFO） */
	uint32_t n = 0;
	VkPresentModeKHR modes[8];
	vkGetPhysicalDeviceSurfacePresentModesKHR(vkPhys, vkSurf, &n, NULL);
	if (n > 8) n = 8;
	vkGetPhysicalDeviceSurfacePresentModesKHR(vkPhys, vkSurf, &n, modes);
	VkPresentModeKHR mode = VK_PRESENT_MODE_FIFO_KHR;
	bool wantShared = vkPresentPref == 5 && vkHasShared && vkPassShared;
	if (wantShared) {
		for (uint32_t i = 0; i < n; ++i) {
			if (modes[i] == VK_PRESENT_MODE_SHARED_DEMAND_REFRESH_X) mode = VK_PRESENT_MODE_SHARED_DEMAND_REFRESH_X;
		}
		if (mode != VK_PRESENT_MODE_SHARED_DEMAND_REFRESH_X) wantShared = false;
	}
	if (!wantShared && extraVideoSync() <= 0) {
		/* 選んだ順に、使えるものを探す。
		 *   MAILBOX：待たずに出す（いちばん新しい絵だけ出る）
		 *   FIFO_LATEST_READY：切り替わりは待つが、たまった中からいちばん新しい絵を出す（ずれ・ちらつきなし）
		 *   IMMEDIATE：待たずにすぐ出す（画面の途中で切り替わることがある） */
		static const VkPresentModeKHR orderAuto[] = { VK_PRESENT_MODE_MAILBOX_KHR, VK_PRESENT_MODE_FIFO_LATEST_READY_EXT, VK_PRESENT_MODE_IMMEDIATE_KHR };
		VkPresentModeKHR want[3];
		int wn = 0;
		switch (vkPresentPref) {
		case 1: want[wn++] = VK_PRESENT_MODE_MAILBOX_KHR; break;
		case 2: want[wn++] = VK_PRESENT_MODE_FIFO_LATEST_READY_EXT; want[wn++] = VK_PRESENT_MODE_MAILBOX_KHR; break;
		case 3: break;
		case 4: want[wn++] = VK_PRESENT_MODE_IMMEDIATE_KHR; break;
		default: for (int k = 0; k < 3; ++k) want[wn++] = orderAuto[k]; break;
		}
		bool picked = false;
		for (int k = 0; k < wn && !picked; ++k) {
			if (want[k] == VK_PRESENT_MODE_FIFO_LATEST_READY_EXT && !vkHasFifoLatest) continue;
			for (uint32_t i = 0; i < n; ++i) {
				if (modes[i] == want[k]) {
					mode = want[k];
					picked = true;
					break;
				}
			}
		}
	}

	uint32_t count = caps.minImageCount + (mode == VK_PRESENT_MODE_MAILBOX_KHR ? 1 : 0);
	if (wantShared) count = 1; /* フロントバッファは 1 枚だけ */
	if (caps.maxImageCount && count > caps.maxImageCount) count = caps.maxImageCount;
	if (count > VK_MAX_IMAGES) count = VK_MAX_IMAGES;

	VkSwapchainCreateInfoKHR sci = {
		.sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR,
		.surface = vkSurf,
		.minImageCount = count,
		.imageFormat = vkSwapFormat,
		.imageColorSpace = VK_COLOR_SPACE_SRGB_NONLINEAR_KHR,
		.imageExtent = vkExtent,
		.imageArrayLayers = 1,
#ifdef VK_HOSTTEST
		.imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
#else
		.imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,
#endif
		.imageSharingMode = VK_SHARING_MODE_EXCLUSIVE,
		/* 画面の向きは Android に回してもらう（どの端末でも正しく出るように） */
		.preTransform = (caps.supportedTransforms & VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR) ? VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR : caps.currentTransform,
		.compositeAlpha = (caps.supportedCompositeAlpha & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR) ? VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR : VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR,
		.presentMode = mode,
		.clipped = VK_TRUE,
	};
#ifdef VK_EXT_present_timing
	vkPtOn = false;
	if (vkHasPt && !wantShared) sci.flags |= VK_SWAPCHAIN_CREATE_PRESENT_TIMING_BIT_EXT | VK_SWAPCHAIN_CREATE_PRESENT_ID_2_BIT_KHR;
	if (sci.flags && vkCreateSwapchainKHR(vkDev, &sci, NULL, &vkSwap) == VK_SUCCESS) {
		/* 時刻の拡張つきで作れた：CLOCK_MONOTONIC の時計を探す */
		vkPtQueueSize(vkDev, vkSwap, 8);
		VkTimeDomainKHR doms[8];
		uint64_t ids[8];
		VkSwapchainTimeDomainPropertiesEXT dp = { .sType = VK_STRUCTURE_TYPE_SWAPCHAIN_TIME_DOMAIN_PROPERTIES_EXT, .timeDomainCount = 8, .pTimeDomains = doms, .pTimeDomainIds = ids };
		uint64_t counter = 0;
		if (vkPtDomains(vkDev, vkSwap, &dp, &counter) == VK_SUCCESS || dp.timeDomainCount) {
			for (uint32_t i = 0; i < dp.timeDomainCount && i < 8; ++i) {
				if (doms[i] == VK_TIME_DOMAIN_CLOCK_MONOTONIC_KHR) {
					vkPtDomain = ids[i];
					vkPtOn = true;
				}
			}
		}
		if (vkPtOn) LOGI("Vulkan：出す時刻を決めて出し、光った時刻を測ります（present_timing）");
		goto swapMade;
	}
	sci.flags = 0;
#endif

	if (vkCreateSwapchainKHR(vkDev, &sci, NULL, &vkSwap) != VK_SUCCESS) {
		if (!wantShared) return false;
		/* フロントバッファを作れない端末：ふつうの出し方で作り直す */
		vkHasShared = false;
		return vkCreateSwapchainNow();
	}
#ifdef VK_EXT_present_timing
swapMade:
#endif
	vkSharedMode = wantShared;
	vkSharedAcquired = false;
	vkGetSwapchainImagesKHR(vkDev, vkSwap, &vkImageCount, NULL);
	if (vkImageCount > VK_MAX_IMAGES) vkImageCount = VK_MAX_IMAGES;
	vkGetSwapchainImagesKHR(vkDev, vkSwap, &vkImageCount, vkSwapImages);
	for (uint32_t i = 0; i < vkImageCount; ++i) {
		VkImageViewCreateInfo vi = {
			.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,
			.image = vkSwapImages[i],
			.viewType = VK_IMAGE_VIEW_TYPE_2D,
			.format = vkSwapFormat,
			.subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
		};
		if (vkCreateImageView(vkDev, &vi, NULL, &vkSwapViews[i]) != VK_SUCCESS) return false;
		VkFramebufferCreateInfo fi = {
			.sType = VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO,
			.renderPass = vkPass,
			.attachmentCount = 1,
			.pAttachments = &vkSwapViews[i],
			.width = vkExtent.width,
			.height = vkExtent.height,
			.layers = 1,
		};
		if (vkCreateFramebuffer(vkDev, &fi, NULL, &vkFbs[i]) != VK_SUCCESS) return false;
	}
	/* 作り直しの記録は、内容（大きさ・出し方・枚数）が前回と変わったときだけ出す。
	 * 同じ内容の作り直しが続く端末で、毎フレーム 1 行出て診断ログが埋まるのを防ぐ */
	static uint32_t logW = 0, logH = 0, logCount = 0;
	static VkPresentModeKHR logMode = VK_PRESENT_MODE_FIFO_KHR;
	static bool logShared = false;
	if (vkExtent.width != logW || vkExtent.height != logH || mode != logMode ||
	    vkImageCount != logCount || vkSharedMode != logShared) {
		logW = vkExtent.width;
		logH = vkExtent.height;
		logMode = mode;
		logCount = vkImageCount;
		logShared = vkSharedMode;
		LOGI("Vulkan：%ux%u・%s・%u 枚", vkExtent.width, vkExtent.height,
		     vkSharedMode ? "SHARED（フロントバッファ）" : mode == VK_PRESENT_MODE_MAILBOX_KHR ? "MAILBOX" : mode == VK_PRESENT_MODE_IMMEDIATE_KHR ? "IMMEDIATE" :
		     mode == VK_PRESENT_MODE_FIFO_LATEST_READY_EXT ? "FIFO_LATEST_READY" : "FIFO", vkImageCount);
	}
	vkSwapDirty = false;
	return true;
}

static uint32_t vkMemType(uint32_t bits, VkMemoryPropertyFlags want) {
	VkPhysicalDeviceMemoryProperties mp;
	vkGetPhysicalDeviceMemoryProperties(vkPhys, &mp);
	for (uint32_t i = 0; i < mp.memoryTypeCount; ++i) {
		if ((bits & (1u << i)) && (mp.memoryTypes[i].propertyFlags & want) == want) return i;
	}
	return 0xFFFFFFFFu;
}

/* ゲームの絵を置く画像：CPU から直接書ける（線形の並び）。コピーの手間がない */
static bool vkCreateTextures(void) {
	for (int i = 0; i < 2; ++i) {
		VkImageCreateInfo ii = {
			.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
			.imageType = VK_IMAGE_TYPE_2D,
			.format = VK_FORMAT_R8G8B8A8_UNORM,
			.extent = { TEX_W, TEX_H, 1 },
			.mipLevels = 1,
			.arrayLayers = 1,
			.samples = VK_SAMPLE_COUNT_1_BIT,
			.tiling = VK_IMAGE_TILING_LINEAR,
			.usage = VK_IMAGE_USAGE_SAMPLED_BIT,
			.sharingMode = VK_SHARING_MODE_EXCLUSIVE,
			.initialLayout = VK_IMAGE_LAYOUT_PREINITIALIZED,
		};
		if (vkCreateImage(vkDev, &ii, NULL, &vkTex[i]) != VK_SUCCESS) return false;
		VkMemoryRequirements mr;
		vkGetImageMemoryRequirements(vkDev, vkTex[i], &mr);
		uint32_t type = vkMemType(mr.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
		if (type == 0xFFFFFFFFu) return false;
		VkMemoryAllocateInfo ai = { .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = mr.size, .memoryTypeIndex = type };
		if (vkAllocateMemory(vkDev, &ai, NULL, &vkTexMem[i]) != VK_SUCCESS) return false;
		vkBindImageMemory(vkDev, vkTex[i], vkTexMem[i], 0);
		VkImageSubresource sub = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0 };
		VkSubresourceLayout lay;
		vkGetImageSubresourceLayout(vkDev, vkTex[i], &sub, &lay);
		if (vkMapMemory(vkDev, vkTexMem[i], 0, VK_WHOLE_SIZE, 0, &vkTexMap[i]) != VK_SUCCESS) return false;
		vkTexMap[i] = (uint8_t*) vkTexMap[i] + lay.offset;
		vkTexRowPitch[i] = lay.rowPitch;
		memset(vkTexMap[i], 0, (size_t) lay.rowPitch * TEX_H);
		VkImageViewCreateInfo vi = {
			.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,
			.image = vkTex[i],
			.viewType = VK_IMAGE_VIEW_TYPE_2D,
			.format = VK_FORMAT_R8G8B8A8_UNORM,
			.subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
		};
		if (vkCreateImageView(vkDev, &vi, NULL, &vkTexView[i]) != VK_SUCCESS) return false;
		vkTexReady[i] = false;
	}
	dirtyReset();
	for (int f = 0; f < 2; ++f) {
		VkSamplerCreateInfo si = {
			.sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO,
			.magFilter = f ? VK_FILTER_LINEAR : VK_FILTER_NEAREST,
			.minFilter = f ? VK_FILTER_LINEAR : VK_FILTER_NEAREST,
			.mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST,
			.addressModeU = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
			.addressModeV = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
			.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
			.maxLod = 0.f,
		};
		if (vkCreateSampler(vkDev, &si, NULL, &vkSamplers[f]) != VK_SUCCESS) return false;
	}
	return true;
}

static bool vkCreatePipelineNow(void) {
	VkAttachmentDescription att = {
		.format = vkSwapFormat,
		.samples = VK_SAMPLE_COUNT_1_BIT,
		.loadOp = VK_ATTACHMENT_LOAD_OP_CLEAR,
		.storeOp = VK_ATTACHMENT_STORE_OP_STORE,
		.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE,
		.stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE,
		.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED,
		.finalLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
	};
	VkAttachmentReference ref = { 0, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL };
	VkSubpassDescription sub = { .pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS, .colorAttachmentCount = 1, .pColorAttachments = &ref };
	VkSubpassDependency dep = {
		.srcSubpass = VK_SUBPASS_EXTERNAL,
		.dstSubpass = 0,
		.srcStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
		.dstStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
		.dstAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
	};
	VkRenderPassCreateInfo rpi = {
		.sType = VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO,
		.attachmentCount = 1, .pAttachments = &att,
		.subpassCount = 1, .pSubpasses = &sub,
		.dependencyCount = 1, .pDependencies = &dep,
	};
	if (vkCreateRenderPass(vkDev, &rpi, NULL, &vkPass) != VK_SUCCESS) return false;
	if (vkHasShared) {
		/* フロントバッファ用：描いたあとも「共有して出している」状態のまま */
		att.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
		att.finalLayout = VK_IMAGE_LAYOUT_SHARED_PRESENT_X;
		ref.layout = VK_IMAGE_LAYOUT_SHARED_PRESENT_X;
		if (vkCreateRenderPass(vkDev, &rpi, NULL, &vkPassShared) != VK_SUCCESS) {
			vkPassShared = VK_NULL_HANDLE;
			vkHasShared = false;
		}
		att.finalLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
		ref.layout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
	}

	VkDescriptorSetLayoutBinding b[2] = {
		{ 0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, NULL },
		{ 1, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, NULL },
	};
	VkDescriptorSetLayoutCreateInfo dli = { .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO, .bindingCount = 2, .pBindings = b };
	if (vkCreateDescriptorSetLayout(vkDev, &dli, NULL, &vkSetLayout) != VK_SUCCESS) return false;
	VkPushConstantRange pr = { VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, sizeof(struct VkPush) };
	VkPipelineLayoutCreateInfo pli = {
		.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,
		.setLayoutCount = 1, .pSetLayouts = &vkSetLayout,
		.pushConstantRangeCount = 1, .pPushConstantRanges = &pr,
	};
	if (vkCreatePipelineLayout(vkDev, &pli, NULL, &vkLayout) != VK_SUCCESS) return false;

	VkShaderModule vs, fs;
	VkShaderModuleCreateInfo smi = { .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO, .codeSize = sizeof(vkVertSpv), .pCode = vkVertSpv };
	if (vkCreateShaderModule(vkDev, &smi, NULL, &vs) != VK_SUCCESS) return false;
	smi.codeSize = sizeof(vkFragSpv);
	smi.pCode = vkFragSpv;
	if (vkCreateShaderModule(vkDev, &smi, NULL, &fs) != VK_SUCCESS) {
		vkDestroyShaderModule(vkDev, vs, NULL);
		return false;
	}
	VkPipelineShaderStageCreateInfo st[2] = {
		{ .sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, .stage = VK_SHADER_STAGE_VERTEX_BIT, .module = vs, .pName = "main" },
		{ .sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, .stage = VK_SHADER_STAGE_FRAGMENT_BIT, .module = fs, .pName = "main" },
	};
	VkPipelineVertexInputStateCreateInfo vin = { .sType = VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO };
	VkPipelineInputAssemblyStateCreateInfo ia = { .sType = VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO, .topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP };
	VkPipelineViewportStateCreateInfo vp = { .sType = VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO, .viewportCount = 1, .scissorCount = 1 };
	VkPipelineRasterizationStateCreateInfo rs = {
		.sType = VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO,
		.polygonMode = VK_POLYGON_MODE_FILL, .cullMode = VK_CULL_MODE_NONE, .frontFace = VK_FRONT_FACE_COUNTER_CLOCKWISE, .lineWidth = 1.f,
	};
	VkPipelineMultisampleStateCreateInfo ms = { .sType = VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO, .rasterizationSamples = VK_SAMPLE_COUNT_1_BIT };
	VkPipelineColorBlendAttachmentState cba = { .colorWriteMask = 0xF };
	VkPipelineColorBlendStateCreateInfo cb = { .sType = VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO, .attachmentCount = 1, .pAttachments = &cba };
	VkDynamicState dyn[2] = { VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR };
	VkPipelineDynamicStateCreateInfo ds = { .sType = VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO, .dynamicStateCount = 2, .pDynamicStates = dyn };
	VkGraphicsPipelineCreateInfo gpi = {
		.sType = VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO,
		.stageCount = 2, .pStages = st,
		.pVertexInputState = &vin, .pInputAssemblyState = &ia, .pViewportState = &vp,
		.pRasterizationState = &rs, .pMultisampleState = &ms, .pColorBlendState = &cb, .pDynamicState = &ds,
		.layout = vkLayout, .renderPass = vkPass, .subpass = 0,
	};
	if (!vkCache) {
		/* 前に残したキャッシュを読む（ドライバーが合わないものは自分で捨てる） */
		void* data = NULL;
		size_t len = 0;
		FILE* f = vkCachePath[0] ? fopen(vkCachePath, "rb") : NULL;
		if (f) {
			fseek(f, 0, SEEK_END);
			long sz = ftell(f);
			fseek(f, 0, SEEK_SET);
			if (sz > 32 && sz < 16 * 1024 * 1024) {
				data = malloc((size_t) sz);
				if (data && fread(data, 1, (size_t) sz, f) == (size_t) sz) len = (size_t) sz;
			}
			fclose(f);
		}
		VkPipelineCacheCreateInfo pci = { .sType = VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO, .initialDataSize = len, .pInitialData = len ? data : NULL };
		if (vkCreatePipelineCache(vkDev, &pci, NULL, &vkCache) != VK_SUCCESS) {
			pci.initialDataSize = 0;
			pci.pInitialData = NULL;
			if (vkCreatePipelineCache(vkDev, &pci, NULL, &vkCache) != VK_SUCCESS) vkCache = VK_NULL_HANDLE;
		} else if (len) {
			atomic_store(&vkCacheLoaded, (int) len);
			LOGI("Vulkan のパイプラインキャッシュを読みました（%u バイト）", (unsigned) len);
		}
		free(data);
	}
	VkResult r = vkCreateGraphicsPipelines(vkDev, vkCache, 1, &gpi, NULL, &vkPipe);
	if (r == VK_SUCCESS && vkCache && vkCachePath[0]) {
		/* 作ったものを含めてファイルに残す（一時ファイル → 入れ替え） */
		size_t len = 0;
		if (vkGetPipelineCacheData(vkDev, vkCache, &len, NULL) == VK_SUCCESS && len > 0 && len < 16 * 1024 * 1024) {
			void* data = malloc(len);
			if (data && vkGetPipelineCacheData(vkDev, vkCache, &len, data) == VK_SUCCESS) {
				char tmp[540];
				snprintf(tmp, sizeof(tmp), "%s.tmp", vkCachePath);
				FILE* f = fopen(tmp, "wb");
				if (f) {
					bool ok = fwrite(data, 1, len, f) == len;
					fclose(f);
					if (ok) rename(tmp, vkCachePath);
				}
			}
			free(data);
		}
	}
	vkDestroyShaderModule(vkDev, vs, NULL);
	vkDestroyShaderModule(vkDev, fs, NULL);
	if (r != VK_SUCCESS) return false;

	VkDescriptorPoolSize ps = { VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 8 };
	VkDescriptorPoolCreateInfo dpi = { .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO, .maxSets = 4, .poolSizeCount = 1, .pPoolSizes = &ps };
	if (vkCreateDescriptorPool(vkDev, &dpi, NULL, &vkPool) != VK_SUCCESS) return false;
	VkDescriptorSetLayout lays[4] = { vkSetLayout, vkSetLayout, vkSetLayout, vkSetLayout };
	VkDescriptorSetAllocateInfo dsa = { .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO, .descriptorPool = vkPool, .descriptorSetCount = 4, .pSetLayouts = lays };
	VkDescriptorSet sets[4];
	if (vkAllocateDescriptorSets(vkDev, &dsa, sets) != VK_SUCCESS) return false;
	for (int cur = 0; cur < 2; ++cur) {
		for (int f = 0; f < 2; ++f) {
			VkDescriptorSet s = sets[cur * 2 + f];
			vkSets[cur][f] = s;
			VkDescriptorImageInfo img[2] = {
				{ vkSamplers[f], vkTexView[cur], VK_IMAGE_LAYOUT_GENERAL },
				{ vkSamplers[f], vkTexView[cur ^ 1], VK_IMAGE_LAYOUT_GENERAL },
			};
			VkWriteDescriptorSet w[2] = {
				{ .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = s, .dstBinding = 0, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, .pImageInfo = &img[0] },
				{ .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = s, .dstBinding = 1, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, .pImageInfo = &img[1] },
			};
			vkUpdateDescriptorSets(vkDev, 2, w, 0, NULL);
		}
	}
	return true;
}

static void vkShutdownAll(void) {
	if (vkDev) {
		vkDeviceWaitIdle(vkDev);
		vkDestroySwapchain();
		if (vkPipe) vkDestroyPipeline(vkDev, vkPipe, NULL);
		if (vkLayout) vkDestroyPipelineLayout(vkDev, vkLayout, NULL);
		if (vkPool) vkDestroyDescriptorPool(vkDev, vkPool, NULL);
		if (vkSetLayout) vkDestroyDescriptorSetLayout(vkDev, vkSetLayout, NULL);
		if (vkPass) vkDestroyRenderPass(vkDev, vkPass, NULL);
		if (vkPassShared) vkDestroyRenderPass(vkDev, vkPassShared, NULL);
		vkPassShared = VK_NULL_HANDLE;
		for (int i = 0; i < 2; ++i) {
			if (vkSamplers[i]) vkDestroySampler(vkDev, vkSamplers[i], NULL);
			if (vkTexView[i]) vkDestroyImageView(vkDev, vkTexView[i], NULL);
			if (vkTex[i]) vkDestroyImage(vkDev, vkTex[i], NULL);
			if (vkTexMem[i]) vkFreeMemory(vkDev, vkTexMem[i], NULL);
			vkSamplers[i] = VK_NULL_HANDLE;
			vkTexView[i] = VK_NULL_HANDLE;
			vkTex[i] = VK_NULL_HANDLE;
			vkTexMem[i] = VK_NULL_HANDLE;
		}
		if (vkFence) vkDestroyFence(vkDev, vkFence, NULL);
		for (int i = 0; i < 2; ++i) {
			if (vkPresFence[i]) vkDestroyFence(vkDev, vkPresFence[i], NULL);
			vkPresFence[i] = VK_NULL_HANDLE;
			vkPresFenceUsed[i] = false;
		}
		if (vkCache) vkDestroyPipelineCache(vkDev, vkCache, NULL);
		vkCache = VK_NULL_HANDLE;
		if (vkAcquired) vkDestroySemaphore(vkDev, vkAcquired, NULL);
		if (vkRendered) vkDestroySemaphore(vkDev, vkRendered, NULL);
		if (vkCmdPool) vkDestroyCommandPool(vkDev, vkCmdPool, NULL);
		vkDestroyDevice(vkDev, NULL);
	}
	if (vkSurf) vkDestroySurfaceKHR(vkInst, vkSurf, NULL);
	if (vkInst) vkDestroyInstance(vkInst, NULL);
	vkPipe = VK_NULL_HANDLE;
	vkLayout = VK_NULL_HANDLE;
	vkPool = VK_NULL_HANDLE;
	vkSetLayout = VK_NULL_HANDLE;
	vkPass = VK_NULL_HANDLE;
	vkFence = VK_NULL_HANDLE;
	vkAcquired = vkRendered = VK_NULL_HANDLE;
	vkCmdPool = VK_NULL_HANDLE;
	vkCmd = VK_NULL_HANDLE;
	vkDev = VK_NULL_HANDLE;
	vkSurf = VK_NULL_HANDLE;
	vkInst = VK_NULL_HANDLE;
	vkActive = false;
}

/* 画面に出た時刻（VK_GOOGLE_display_timing） */
#define VK_TIMING_RING 64
static bool vkHasTiming = false;
static PFN_vkGetPastPresentationTimingGOOGLE vkPastTiming = NULL;
static uint32_t vkPresentId = 0;
static int64_t vkSubmitAt[VK_TIMING_RING];

static void vkCollectTiming(void) {
	VkPastPresentationTimingGOOGLE t[8];
	uint32_t n = 8;
	if (vkPastTiming(vkDev, vkSwap, &n, t) != VK_SUCCESS && n == 0) return;
	for (uint32_t i = 0; i < n; ++i) {
		if (vkPresentId - t[i].presentID >= VK_TIMING_RING) continue;
		displayFeedback(vkSubmitAt[t[i].presentID % VK_TIMING_RING], (int64_t) t[i].actualPresentTime);
	}
}

#ifdef VK_EXT_present_timing
/* 新しい拡張で：実際に光った時刻を集める */
static void vkCollectTimingExt(void) {
	VkPresentStageTimeEXT st[8][1];
	VkPastPresentationTimingEXT t[8];
	for (int i = 0; i < 8; ++i) {
		memset(&t[i], 0, sizeof(t[i]));
		t[i].sType = VK_STRUCTURE_TYPE_PAST_PRESENTATION_TIMING_EXT;
		t[i].presentStageCount = 1;
		t[i].pPresentStages = st[i];
	}
	VkPastPresentationTimingInfoEXT ii = { .sType = VK_STRUCTURE_TYPE_PAST_PRESENTATION_TIMING_INFO_EXT, .flags = VK_PAST_PRESENTATION_TIMING_ALLOW_OUT_OF_ORDER_RESULTS_BIT_EXT, .swapchain = vkSwap };
	VkPastPresentationTimingPropertiesEXT pp = { .sType = VK_STRUCTURE_TYPE_PAST_PRESENTATION_TIMING_PROPERTIES_EXT, .presentationTimingCount = 8, .pPresentationTimings = t };
	VkResult r = vkPtPast(vkDev, &ii, &pp);
	if (r != VK_SUCCESS && r != VK_INCOMPLETE) return;
	for (uint32_t i = 0; i < pp.presentationTimingCount && i < 8; ++i) {
		if (!t[i].reportComplete || !t[i].presentStageCount || !st[i][0].time) continue;
		if (vkPtId - t[i].presentId >= VK_TIMING_RING) continue;
		displayFeedback(vkSubmitAt[t[i].presentId % VK_TIMING_RING], (int64_t) st[i][0].time);
	}
}
#endif

/* 画面を Vulkan で使えるようにする。できなければ false（OpenGL を使う） */
static bool vkAttach(ANativeWindow* win) {
	if (!vkWanted || vkBroken) return false;
	vkWindow = win;
	if (!vkInst) {
#ifdef VK_HOSTTEST
		const char* exts[] = { VK_KHR_SURFACE_EXTENSION_NAME, "VK_EXT_headless_surface" };
#else
		const char* exts[] = { VK_KHR_SURFACE_EXTENSION_NAME, VK_KHR_ANDROID_SURFACE_EXTENSION_NAME };
#endif
		/* swapchain_maintenance1 に要る surface_maintenance1 などがあれば足す */
		const char* iext[6];
		uint32_t ien = 0;
		iext[ien++] = exts[0];
		iext[ien++] = exts[1];
		vkInstSurfMaint = false;
		{
			uint32_t en = 0;
			vkEnumerateInstanceExtensionProperties(NULL, &en, NULL);
			VkExtensionProperties* ep = en ? calloc(en, sizeof(*ep)) : NULL;
			bool caps2 = false, sm1 = false;
			if (ep && vkEnumerateInstanceExtensionProperties(NULL, &en, ep) == VK_SUCCESS) {
				for (uint32_t i = 0; i < en; ++i) {
					if (!strcmp(ep[i].extensionName, "VK_KHR_get_surface_capabilities2")) caps2 = true;
					if (!strcmp(ep[i].extensionName, "VK_EXT_surface_maintenance1")) sm1 = true;
				}
			}
			free(ep);
			if (vkWantPresentFence && caps2 && sm1) {
				iext[ien++] = "VK_KHR_get_surface_capabilities2";
				iext[ien++] = "VK_EXT_surface_maintenance1";
				vkInstSurfMaint = true;
			} else if (caps2) {
				iext[ien++] = "VK_KHR_get_surface_capabilities2"; /* フロントバッファ・出す時刻の拡張に要る */
			}
			vkInstCaps2 = caps2;
		}
		/* Vulkan 1.1 が使えれば 1.1 で作る（present_wait の機能を調べるため） */
		uint32_t instVer = VK_API_VERSION_1_0;
		{
			PFN_vkEnumerateInstanceVersion ev = (PFN_vkEnumerateInstanceVersion) vkGetInstanceProcAddr(NULL, "vkEnumerateInstanceVersion");
			if (ev && ev(&instVer) != VK_SUCCESS) instVer = VK_API_VERSION_1_0;
		}
		vkInstApi11 = instVer >= VK_API_VERSION_1_1;
		VkApplicationInfo app = { .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .pApplicationName = "mGBA for Android", .apiVersion = vkInstApi11 ? VK_API_VERSION_1_1 : VK_API_VERSION_1_0 };
		VkInstanceCreateInfo ii = { .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app, .enabledExtensionCount = ien, .ppEnabledExtensionNames = iext };
		if (vkCreateInstance(&ii, NULL, &vkInst) != VK_SUCCESS) {
			/* 足した拡張で作れない：元の 2 つで */
			vkInstSurfMaint = false;
			vkInstCaps2 = false;
			ii.enabledExtensionCount = 2;
			ii.ppEnabledExtensionNames = exts;
			if (vkCreateInstance(&ii, NULL, &vkInst) != VK_SUCCESS) goto fail;
		}
	}
	if (vkSurf) {
		vkDestroySwapchain();
		vkDestroySurfaceKHR(vkInst, vkSurf, NULL);
		vkSurf = VK_NULL_HANDLE;
	}
#ifdef VK_HOSTTEST
	VkHeadlessSurfaceCreateInfoEXT hsi = { .sType = VK_STRUCTURE_TYPE_HEADLESS_SURFACE_CREATE_INFO_EXT };
	PFN_vkCreateHeadlessSurfaceEXT mk = (PFN_vkCreateHeadlessSurfaceEXT) vkGetInstanceProcAddr(vkInst, "vkCreateHeadlessSurfaceEXT");
	if (!mk || mk(vkInst, &hsi, NULL, &vkSurf) != VK_SUCCESS) goto fail;
#else
	VkAndroidSurfaceCreateInfoKHR asi = { .sType = VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR, .window = win };
	if (vkCreateAndroidSurfaceKHR(vkInst, &asi, NULL, &vkSurf) != VK_SUCCESS) goto fail;
#endif
	if (!vkDev) {
		uint32_t n = 0;
		vkEnumeratePhysicalDevices(vkInst, &n, NULL);
		if (!n) goto fail;
		VkPhysicalDevice devs[4];
		if (n > 4) n = 4;
		vkEnumeratePhysicalDevices(vkInst, &n, devs);
		vkPhys = devs[0];
		uint32_t qn = 0;
		vkGetPhysicalDeviceQueueFamilyProperties(vkPhys, &qn, NULL);
		VkQueueFamilyProperties qp[8];
		if (qn > 8) qn = 8;
		vkGetPhysicalDeviceQueueFamilyProperties(vkPhys, &qn, qp);
		bool found = false;
		for (uint32_t i = 0; i < qn && !found; ++i) {
			VkBool32 present = VK_FALSE;
			vkGetPhysicalDeviceSurfaceSupportKHR(vkPhys, i, vkSurf, &present);
			if ((qp[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) && present) {
				vkQueueFamily = i;
				found = true;
			}
		}
		if (!found) goto fail;
		float prio = 1.f;
		VkDeviceQueueCreateInfo qi = { .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueFamilyIndex = vkQueueFamily, .queueCount = 1, .pQueuePriorities = &prio };
		/* 画面に出た時刻を教えてもらえるか（VK_GOOGLE_display_timing。Android の多くの端末にある） */
		vkHasTiming = false;
		vkHasFifoLatest = false;
		vkHasPresentWait = false;
		bool extPresentId = false, extPresentWait = false, extSwapMaint = false, extShared = false, extPt = false, extPid2 = false;
		vkHasShared = false;
		vkHasIncr = false;
		vkHasPresentFence = false;
		{
			uint32_t en = 0;
			vkEnumerateDeviceExtensionProperties(vkPhys, NULL, &en, NULL);
			VkExtensionProperties* ep = en ? calloc(en, sizeof(*ep)) : NULL;
			if (ep && vkEnumerateDeviceExtensionProperties(vkPhys, NULL, &en, ep) == VK_SUCCESS) {
				for (uint32_t i = 0; i < en; ++i) {
					if (!strcmp(ep[i].extensionName, "VK_GOOGLE_display_timing")) vkHasTiming = true;
					if (!strcmp(ep[i].extensionName, "VK_EXT_present_mode_fifo_latest_ready")) vkHasFifoLatest = true;
					if (!strcmp(ep[i].extensionName, "VK_KHR_present_id")) extPresentId = true;
					if (!strcmp(ep[i].extensionName, "VK_KHR_present_wait")) extPresentWait = true;
					if (!strcmp(ep[i].extensionName, "VK_EXT_swapchain_maintenance1")) extSwapMaint = true;
					if (!strcmp(ep[i].extensionName, "VK_KHR_shared_presentable_image")) extShared = true;
					if (!strcmp(ep[i].extensionName, "VK_EXT_present_timing")) extPt = true;
					if (!strcmp(ep[i].extensionName, "VK_KHR_incremental_present")) vkHasIncr = true;
					if (!strcmp(ep[i].extensionName, "VK_KHR_present_id2")) extPid2 = true;
				}
			}
			free(ep);
		}
		const char* dext[12] = { VK_KHR_SWAPCHAIN_EXTENSION_NAME };
		uint32_t dn = 1;
		if (vkHasTiming) dext[dn++] = "VK_GOOGLE_display_timing";
		if (vkHasFifoLatest) dext[dn++] = "VK_EXT_present_mode_fifo_latest_ready";
		VkPhysicalDevicePresentModeFifoLatestReadyFeaturesEXT fifoLatest = {
			.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_MODE_FIFO_LATEST_READY_FEATURES_EXT, .presentModeFifoLatestReady = VK_TRUE
		};
		void* chain = vkHasFifoLatest ? (void*) &fifoLatest : NULL;
#ifdef VK_KHR_present_wait
		/* 画面に出たのを待てるか（present_id・present_wait。機能も調べる） */
		VkPhysicalDevicePresentIdFeaturesKHR pidF = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_ID_FEATURES_KHR };
		VkPhysicalDevicePresentWaitFeaturesKHR pwF = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_WAIT_FEATURES_KHR, .pNext = &pidF };
		if (vkWantPresentWait && extPresentId && extPresentWait && vkInstApi11) {
			PFN_vkGetPhysicalDeviceFeatures2 gf = (PFN_vkGetPhysicalDeviceFeatures2) vkGetInstanceProcAddr(vkInst, "vkGetPhysicalDeviceFeatures2");
			if (gf) {
				VkPhysicalDeviceFeatures2 f2 = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2, .pNext = &pwF };
				gf(vkPhys, &f2);
				if (pwF.presentWait && pidF.presentId) {
					vkHasPresentWait = true;
					dext[dn++] = "VK_KHR_present_id";
					dext[dn++] = "VK_KHR_present_wait";
					pwF.pNext = &pidF;
					pidF.pNext = chain;
					chain = &pwF;
				}
			}
		}
#else
		(void) extPresentId;
		(void) extPresentWait;
#endif
#ifdef VK_EXT_swapchain_maintenance1
		/* 出した絵を画面側が受け取ったら知らせる印（present_wait がない端末で、たまりすぎを防ぐ） */
		VkPhysicalDeviceSwapchainMaintenance1FeaturesEXT smF = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SWAPCHAIN_MAINTENANCE_1_FEATURES_EXT };
		if (vkWantPresentFence && extSwapMaint && vkInstSurfMaint && vkInstApi11) {
			PFN_vkGetPhysicalDeviceFeatures2 gf = (PFN_vkGetPhysicalDeviceFeatures2) vkGetInstanceProcAddr(vkInst, "vkGetPhysicalDeviceFeatures2");
			if (gf) {
				VkPhysicalDeviceFeatures2 f2 = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2, .pNext = &smF };
				gf(vkPhys, &f2);
				if (smF.swapchainMaintenance1) {
					vkHasPresentFence = true;
					dext[dn++] = "VK_EXT_swapchain_maintenance1";
					smF.pNext = chain;
					chain = &smF;
				}
			}
		}
#else
		(void) extSwapMaint;
#endif
#ifdef VK_EXT_present_timing
		/* 新しい出す時刻の拡張（present_wait を使わないとき。present_id2 も要る） */
		vkHasPt = false;
		VkPhysicalDevicePresentTimingFeaturesEXT ptF = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_TIMING_FEATURES_EXT };
		VkPhysicalDevicePresentId2FeaturesKHR pid2F = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_ID_2_FEATURES_KHR, .pNext = &ptF };
		if (extPt && extPid2 && !vkHasPresentWait && vkInstApi11 && vkInstCaps2) {
			PFN_vkGetPhysicalDeviceFeatures2 gf = (PFN_vkGetPhysicalDeviceFeatures2) vkGetInstanceProcAddr(vkInst, "vkGetPhysicalDeviceFeatures2");
			if (gf) {
				VkPhysicalDeviceFeatures2 f2 = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2, .pNext = &pid2F };
				gf(vkPhys, &f2);
				if (ptF.presentTiming && ptF.presentAtAbsoluteTime && pid2F.presentId2) {
					vkHasPt = true;
					dext[dn++] = "VK_KHR_present_id2";
					dext[dn++] = "VK_EXT_present_timing";
					ptF.presentAtRelativeTime = VK_FALSE;
					ptF.pNext = chain;
					chain = &pid2F;
				}
			}
		}
#else
		(void) extPt;
		(void) extPid2;
#endif
		if (vkHasIncr && damageWanted) dext[dn++] = "VK_KHR_incremental_present";
		else vkHasIncr = false;
		if (vkPresentPref == 5 && extShared && vkInstCaps2 && vkInstApi11) {
			vkHasShared = true;
			dext[dn++] = "VK_KHR_shared_presentable_image";
		}
		VkDeviceCreateInfo di = { .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .pNext = chain, .queueCreateInfoCount = 1, .pQueueCreateInfos = &qi, .enabledExtensionCount = dn, .ppEnabledExtensionNames = dext };
		if (vkCreateDevice(vkPhys, &di, NULL, &vkDev) != VK_SUCCESS) {
			bool any = vkHasFifoLatest || vkHasPresentWait || vkHasPresentFence || vkHasShared;
#ifdef VK_EXT_present_timing
			any = any || vkHasPt;
			vkHasPt = false;
#endif
			any = any || vkHasIncr;
			vkHasIncr = false;
			if (!any) goto fail;
			vkHasShared = false;
			/* 新しい拡張をつけると作れない端末：外してもう一度 */
			vkHasFifoLatest = false;
			vkHasPresentWait = false;
			vkHasPresentFence = false;
			di.pNext = NULL;
			di.enabledExtensionCount = vkHasTiming ? 2 : 1;
			if (vkCreateDevice(vkPhys, &di, NULL, &vkDev) != VK_SUCCESS) goto fail;
		}
#ifdef VK_KHR_present_wait
		vkWaitForPresentFn = vkHasPresentWait ? (PFN_vkWaitForPresentKHR) vkGetDeviceProcAddr(vkDev, "vkWaitForPresentKHR") : NULL;
		if (!vkWaitForPresentFn) vkHasPresentWait = false;
		if (vkHasPresentWait) LOGI("Vulkan：画面に出たのを確かめてから次を作ります（present_wait）");
#endif
		vkWaitId = 0;
		if (vkHasPresentFence) {
			VkFenceCreateInfo fci = { .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO };
			for (int i = 0; i < 2; ++i) {
				if (vkCreateFence(vkDev, &fci, NULL, &vkPresFence[i]) != VK_SUCCESS) vkHasPresentFence = false;
				vkPresFenceUsed[i] = false;
			}
			if (vkHasPresentFence) LOGI("Vulkan：出した絵を画面側が受け取ったのを確かめてから次を出します（swapchain_maintenance1）");
		}
#ifdef VK_EXT_present_timing
		if (vkHasPt) {
			vkPtQueueSize = (PFN_vkSetSwapchainPresentTimingQueueSizeEXT) vkGetDeviceProcAddr(vkDev, "vkSetSwapchainPresentTimingQueueSizeEXT");
			vkPtDomains = (PFN_vkGetSwapchainTimeDomainPropertiesEXT) vkGetDeviceProcAddr(vkDev, "vkGetSwapchainTimeDomainPropertiesEXT");
			vkPtPast = (PFN_vkGetPastPresentationTimingEXT) vkGetDeviceProcAddr(vkDev, "vkGetPastPresentationTimingEXT");
			if (!vkPtQueueSize || !vkPtDomains || !vkPtPast) vkHasPt = false;
		}
#endif
		vkPastTiming = vkHasTiming ? (PFN_vkGetPastPresentationTimingGOOGLE) vkGetDeviceProcAddr(vkDev, "vkGetPastPresentationTimingGOOGLE") : NULL;
		if (!vkPastTiming) vkHasTiming = false;
		vkGetDeviceQueue(vkDev, vkQueueFamily, 0, &vkQueue);

		/* 画面の形式：RGBA か BGRA */
		uint32_t fn = 0;
		vkGetPhysicalDeviceSurfaceFormatsKHR(vkPhys, vkSurf, &fn, NULL);
		VkSurfaceFormatKHR fmts[16];
		if (fn > 16) fn = 16;
		vkGetPhysicalDeviceSurfaceFormatsKHR(vkPhys, vkSurf, &fn, fmts);
		if (!fn) goto fail;
		vkSwapFormat = fmts[0].format;
		for (uint32_t i = 0; i < fn; ++i) {
			if (fmts[i].format == VK_FORMAT_R8G8B8A8_UNORM || fmts[i].format == VK_FORMAT_B8G8R8A8_UNORM) {
				vkSwapFormat = fmts[i].format;
				break;
			}
		}
		VkCommandPoolCreateInfo cpi = { .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT, .queueFamilyIndex = vkQueueFamily };
		if (vkCreateCommandPool(vkDev, &cpi, NULL, &vkCmdPool) != VK_SUCCESS) goto fail;
		VkCommandBufferAllocateInfo cai = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = vkCmdPool, .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = 1 };
		if (vkAllocateCommandBuffers(vkDev, &cai, &vkCmd) != VK_SUCCESS) goto fail;
		VkFenceCreateInfo fci = { .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO, .flags = VK_FENCE_CREATE_SIGNALED_BIT };
		VkSemaphoreCreateInfo sci = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO };
		if (vkCreateFence(vkDev, &fci, NULL, &vkFence) != VK_SUCCESS) goto fail;
		if (vkCreateSemaphore(vkDev, &sci, NULL, &vkAcquired) != VK_SUCCESS) goto fail;
		if (vkCreateSemaphore(vkDev, &sci, NULL, &vkRendered) != VK_SUCCESS) goto fail;
		if (!vkCreateTextures() || !vkCreatePipelineNow()) goto fail;
		VkPhysicalDeviceProperties pp;
		vkGetPhysicalDeviceProperties(vkPhys, &pp);
		LOGI("Vulkan で画面に出します（%s）", pp.deviceName);
	}
	if (!vkCreateSwapchainNow()) goto fail;
	setWindowFrameRate(win);
	vkActive = true;
	return true;
fail:
	LOGE("Vulkan を使えないので OpenGL にします");
	vkShutdownAll();
	vkBroken = true;
	return false;
}

/* 画面がなくなる・変わる */
static void vkDetach(void) {
	if (!vkDev) return;
	vkDestroySwapchain();
	if (vkSurf) vkDestroySurfaceKHR(vkInst, vkSurf, NULL);
	vkSurf = VK_NULL_HANDLE;
	vkActive = false;
}

static const color_t* vkDamageSrc = NULL;
/* 1 枚出す（GL の presentFrameEx と同じ働き） */
static void vkPresent(bool newFrame, bool black) {
	if (!vkActive || !videoBuffer) return;
	if (vkSwapDirty || !vkSwap) {
		vkDestroySwapchain();
		if (!vkCreateSwapchainNow()) return;
	}
	/* 前の 1 枚が描き終わるのを待つ（描きためない） */
	vkWaitForFences(vkDev, 1, &vkFence, VK_TRUE, UINT64_MAX);
#ifdef VK_KHR_present_wait
	/* 前の絵が画面に出るまで待つ（たまった絵の分の遅れをなくす。待ちすぎないよう 1 回の切り替わりまで） */
	if (vkHasPresentWait && vkWaitId > 0) {
		int64_t wp = atomic_load(&vsyncPeriod);
		vkWaitForPresentFn(vkDev, vkSwap, vkWaitId, (uint64_t) (wp > 0 ? wp : 16666667));
	}
#endif
	/* present_wait がないとき：前に出した絵を画面側が受け取るまで待つ（待ちすぎないよう 1 回の切り替わりまで） */
	if (vkHasPresentFence && !vkHasPresentWait) {
		int prev = vkPresFenceCur ^ 1;
		if (vkPresFenceUsed[prev]) {
			int64_t wp = atomic_load(&vsyncPeriod);
			vkWaitForFences(vkDev, 1, &vkPresFence[prev], VK_TRUE, (uint64_t) (wp > 0 ? wp : 16666667));
		}
	}

	if (newFrame && !black) {
		vkCur ^= 1;
		/* 絵を GPU から見えるメモリーに直接書く */
		const color_t* src = (aheadCore && aheadValid && aheadVideo) ? aheadVideo : videoBuffer;
		src = lcdGhost(src, true); /* GB の液晶の残像 */
		src = avDelay(src); /* 音が遅れて届くときは、絵も遅らせる */
		vkDamageSrc = src;
		uint8_t* dst = vkTexMap[vkCur];
		unsigned y0, y1;
		if (dirtyRange(vkCur, src, vidW, vidH, &y0, &y1)) { /* 変わった行だけ */
			for (unsigned y = y0; y < y1 && y < TEX_H; ++y) {
				memcpy(dst + (size_t) y * vkTexRowPitch[vkCur], src + (size_t) y * MAX_W, (size_t) vidW * 4);
			}
		}
	}

	uint32_t idx = 0;
	VkResult r = VK_SUCCESS;
	bool waitAcquire = true;
	if (vkSharedMode && vkSharedAcquired) {
		waitAcquire = false; /* フロントバッファ：一度受け取った 1 枚をずっと使う */
	} else {
		r = vkAcquireNextImageKHR(vkDev, vkSwap, UINT64_MAX, vkAcquired, VK_NULL_HANDLE, &idx);
		if (r == VK_ERROR_OUT_OF_DATE_KHR) {
			vkSwapDirty = true;
			return;
		}
		if (r != VK_SUCCESS && r != VK_SUBOPTIMAL_KHR) return;
		if (vkSharedMode) vkSharedAcquired = true;
	}
	vkResetFences(vkDev, 1, &vkFence);
	vkResetCommandBuffer(vkCmd, 0);
	VkCommandBufferBeginInfo bi = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO, .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT };
	vkBeginCommandBuffer(vkCmd, &bi);
	/* 絵の画像を「シェーダーで読める」状態にする（CPU が書いた分を見せる） */
	for (int i = 0; i < 2; ++i) {
		VkImageMemoryBarrier b = {
			.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
			.srcAccessMask = VK_ACCESS_HOST_WRITE_BIT,
			.dstAccessMask = VK_ACCESS_SHADER_READ_BIT,
			.oldLayout = vkTexReady[i] ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_PREINITIALIZED,
			.newLayout = VK_IMAGE_LAYOUT_GENERAL,
			.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
			.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
			.image = vkTex[i],
			.subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
		};
		vkCmdPipelineBarrier(vkCmd, VK_PIPELINE_STAGE_HOST_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, 0, NULL, 0, NULL, 1, &b);
		vkTexReady[i] = true;
	}
	VkClearValue clear = { .color = { { 0.f, 0.f, 0.f, 1.f } } };
	VkRenderPassBeginInfo rbi = {
		.sType = VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO,
		.renderPass = vkSharedMode ? vkPassShared : vkPass,
		.framebuffer = vkFbs[idx],
		.renderArea = { { 0, 0 }, vkExtent },
		.clearValueCount = 1, .pClearValues = &clear,
	};
	vkCmdBeginRenderPass(vkCmd, &rbi, VK_SUBPASS_CONTENTS_INLINE);
	if (!black) {
		int mode = atomic_load(&filterMode);
		VkViewport vp = { 0.f, 0.f, (float) vkExtent.width, (float) vkExtent.height, 0.f, 1.f };
		VkRect2D sc = { { 0, 0 }, vkExtent };
		vkCmdSetViewport(vkCmd, 0, 1, &vp);
		vkCmdSetScissor(vkCmd, 0, 1, &sc);
		vkCmdBindPipeline(vkCmd, VK_PIPELINE_BIND_POINT_GRAPHICS, vkPipe);
		vkCmdBindDescriptorSets(vkCmd, VK_PIPELINE_BIND_POINT_GRAPHICS, vkLayout, 0, 1, &vkSets[vkCur][mode == 0 ? 0 : 1], 0, NULL);
		struct VkPush pc;
		memset(&pc, 0, sizeof(pc));
		pc.uvMax[0] = (float) vidW / TEX_W;
		pc.uvMax[1] = (float) vidH / TEX_H;
		pc.texSize[0] = TEX_W;
		pc.texSize[1] = TEX_H;
		float sx = (float) (vkExtent.width / vidW), sy = (float) (vkExtent.height / vidH);
		pc.scale[0] = sx < 1.f ? 1.f : sx;
		pc.scale[1] = sy < 1.f ? 1.f : sy;
		pc.maxUv[0] = ((float) vidW - 0.5f) / TEX_W;
		pc.maxUv[1] = ((float) vidH - 0.5f) / TEX_H;
		pc.sharp = mode == 1 ? 1.f : 0.f;
		static const float ghost[4] = { 0.f, 0.25f, 0.5f, 0.65f };
		int gl = atomic_load(&ghostLevel);
		if (gl <= 0 && atomic_load(&frameBlend)) gl = 2;
		pc.blend = gl >= 4 ? 0.f : ghost[gl < 0 ? 0 : gl]; /* 4 = 液晶の残像（CPU でやる） */
		{ int f_ = atomic_load(&screenEffect); pc.fx = f_ >= 7 ? 0.f : (float) f_; } /* 7 以上は OpenGL だけ */
		pc.color = colorKindNow();
		pc.one = 1.f;
		vkCmdPushConstants(vkCmd, vkLayout, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, sizeof(pc), &pc);
		vkCmdDraw(vkCmd, 4, 1, 0, 0);
	}
	vkCmdEndRenderPass(vkCmd);
	vkEndCommandBuffer(vkCmd);
	VkPipelineStageFlags wait = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
	VkSubmitInfo si = {
		.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
		.waitSemaphoreCount = waitAcquire ? 1 : 0, .pWaitSemaphores = &vkAcquired, .pWaitDstStageMask = &wait,
		.commandBufferCount = 1, .pCommandBuffers = &vkCmd,
		.signalSemaphoreCount = 1, .pSignalSemaphores = &vkRendered,
	};
	if (vkQueueSubmit(vkQueue, 1, &si, vkFence) != VK_SUCCESS) return;
	VkPresentInfoKHR pi = {
		.sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR,
		.waitSemaphoreCount = 1, .pWaitSemaphores = &vkRendered,
		.swapchainCount = 1, .pSwapchains = &vkSwap, .pImageIndices = &idx,
	};
	/* 出した時刻を覚えておき、あとで「実際に画面に出た時刻」と比べる */
	VkPresentTimeGOOGLE pt = { .presentID = ++vkPresentId, .desiredPresentTime = 0 };
	VkPresentTimesInfoGOOGLE pti = { .sType = VK_STRUCTURE_TYPE_PRESENT_TIMES_INFO_GOOGLE, .swapchainCount = 1, .pTimes = &pt };
	if (vkHasTiming) {
		pi.pNext = &pti;
		vkSubmitAt[vkPresentId % VK_TIMING_RING] = nowNs();
		/* 出したい時刻：次の切り替わり（出る時刻をそろえ、早すぎる出し方を防ぐ） */
		if (presentTimeWanted) pt.desiredPresentTime = (uint64_t) vsyncPresentTarget(nowNs() + 2000000);
	}
#ifdef VK_EXT_present_timing
	/* 新しい拡張：出したい時刻（いちばん近い切り替わり）と、光った時刻を測る頼み */
	uint64_t ptId = vkPtId + 1;
	VkPresentId2KHR pid2 = { .sType = VK_STRUCTURE_TYPE_PRESENT_ID_2_KHR, .swapchainCount = 1, .pPresentIds = &ptId };
	VkPresentTimingInfoEXT pti2 = { .sType = VK_STRUCTURE_TYPE_PRESENT_TIMING_INFO_EXT, .timeDomainId = vkPtDomain,
		.presentStageQueries = VK_PRESENT_STAGE_IMAGE_FIRST_PIXEL_VISIBLE_BIT_EXT, .targetTimeDomainPresentStage = VK_PRESENT_STAGE_IMAGE_FIRST_PIXEL_VISIBLE_BIT_EXT };
	VkPresentTimingsInfoEXT ptis = { .sType = VK_STRUCTURE_TYPE_PRESENT_TIMINGS_INFO_EXT, .swapchainCount = 1, .pTimingInfos = &pti2 };
	if (vkPtOn && !vkHasTiming) {
		if (presentTimeWanted) {
			pti2.targetTime = (uint64_t) vsyncPresentTarget(nowNs() + 2000000);
			pti2.flags = VK_PRESENT_TIMING_INFO_PRESENT_AT_NEAREST_REFRESH_CYCLE_BIT_EXT;
		}
		vkSubmitAt[ptId % VK_TIMING_RING] = nowNs();
		pid2.pNext = pi.pNext;
		ptis.pNext = &pid2;
		pi.pNext = &ptis;
	}
#endif
#ifdef VK_KHR_present_wait
	uint64_t myId = vkWaitId + 1;
	VkPresentIdKHR pid = { .sType = VK_STRUCTURE_TYPE_PRESENT_ID_KHR, .swapchainCount = 1, .pPresentIds = &myId };
	if (vkHasPresentWait) {
		pid.pNext = pi.pNext;
		pi.pNext = &pid;
	}
#endif
#ifdef VK_EXT_swapchain_maintenance1
	VkSwapchainPresentFenceInfoEXT pfi = { .sType = VK_STRUCTURE_TYPE_SWAPCHAIN_PRESENT_FENCE_INFO_EXT, .swapchainCount = 1 };
	int pfSlot = vkPresFenceCur;
	bool pfOk = false;
	if (vkHasPresentFence) {
		/* この印を前に使っていたら、終わっているのを確かめてから使い直す */
		if (vkPresFenceUsed[pfSlot] && vkWaitForFences(vkDev, 1, &vkPresFence[pfSlot], VK_TRUE, 50000000ULL) != VK_SUCCESS) {
			pfOk = false;
		} else {
			vkResetFences(vkDev, 1, &vkPresFence[pfSlot]);
			pfi.pFences = &vkPresFence[pfSlot];
			pfi.pNext = pi.pNext;
			pi.pNext = &pfi;
			pfOk = true;
		}
	}
#endif
	/* 変わった所だけを知らせる（黒挿入・フロントバッファのときは全体） */
	VkRectLayerKHR dmgRect;
	VkPresentRegionKHR dmgRegion = { .rectangleCount = 1, .pRectangles = &dmgRect };
	VkPresentRegionsKHR dmgInfo = { .sType = VK_STRUCTURE_TYPE_PRESENT_REGIONS_KHR, .swapchainCount = 1, .pRegions = &dmgRegion };
	if (vkHasIncr && damageWanted && !black && !vkSharedMode && !extraBfi() && vkDamageSrc) {
		int f_ = atomic_load(&screenEffect);
		uint64_t key = (uint64_t) vkExtent.width * 7919u + (uint64_t) vkExtent.height * 104729u + (uint64_t) f_ * 31u + (uint64_t) atomic_load(&filterMode) * 131u +
			(uint64_t) atomic_load(&ghostLevel) * 17u + (uint64_t) atomic_load(&frameBlend) * 19u + (uint64_t) (colorKindNow() * 1000.f) * 23u +
			(uint64_t) vidW * 43u + (uint64_t) vidH * 47u;
		unsigned y0 = 0, y1 = 1;
		if (!damageCompute(&vkDamage, vkDamageSrc, vidW, vidH, key, &y0, &y1)) {
			y0 = 0;
			y1 = 1;
		}
		if (!(y0 == 0 && y1 == vidH)) {
			int top, bottom;
			damageToScreen(y0, y1, vidH, (int) vkExtent.height, &top, &bottom);
			dmgRect.offset.x = 0;
			dmgRect.offset.y = top;
			dmgRect.extent.width = vkExtent.width;
			dmgRect.extent.height = (uint32_t) (bottom - top > 0 ? bottom - top : 1);
			dmgRect.layer = 0;
			dmgInfo.pNext = pi.pNext;
			pi.pNext = &dmgInfo;
		}
	} else if (newFrame || black) {
		damageReset(&vkDamage); /* 新しい絵を比べられなかった：次は全体 */
	}
	vkDamageSrc = NULL;
	r = vkQueuePresentKHR(vkQueue, &pi);
#ifdef VK_EXT_swapchain_maintenance1
	if (pfOk && (r == VK_SUCCESS || r == VK_SUBOPTIMAL_KHR)) {
		vkPresFenceUsed[pfSlot] = true;
		vkPresFenceCur ^= 1;
	}
#endif
#ifdef VK_KHR_present_wait
	if (vkHasPresentWait && (r == VK_SUCCESS || r == VK_SUBOPTIMAL_KHR)) vkWaitId = myId;
#endif
	if (vkHasTiming) vkCollectTiming();
#ifdef VK_EXT_present_timing
	if (vkPtOn && !vkHasTiming && (r == VK_SUCCESS || r == VK_SUBOPTIMAL_KHR)) {
		vkPtId = ptId;
		vkCollectTimingExt();
	}
#endif
	if (r == VK_ERROR_OUT_OF_DATE_KHR) {
		vkSwapDirty = true;
	} else if (r == VK_SUBOPTIMAL_KHR) {
		/* SUBOPTIMAL は「今の画面でも出せるが最適ではない」というだけで、
		 * 端末によっては毎フレーム返り続ける。そのたびに作り直すと
		 * 毎フレーム vkDeviceWaitIdle と生成・破棄が走るので、
		 * 画面の大きさが本当に変わったときだけ作り直す */
		VkSurfaceCapabilitiesKHR capsNow;
		if (vkGetPhysicalDeviceSurfaceCapabilitiesKHR(vkPhys, vkSurf, &capsNow) == VK_SUCCESS &&
		    capsNow.currentExtent.width != 0xFFFFFFFFu &&
		    (capsNow.currentExtent.width != vkExtent.width || capsNow.currentExtent.height != vkExtent.height)) {
			vkSwapDirty = true;
		}
	}
#ifdef VK_HOSTTEST
	vkLastIndex = idx;
#endif
}

#ifdef VK_HOSTTEST
/* テスト用：最後に出した絵を読み出す（RGBA） */
static bool vkTestReadback(uint8_t* out) {
	vkDeviceWaitIdle(vkDev);
	VkDeviceSize size = (VkDeviceSize) vkExtent.width * vkExtent.height * 4;
	VkBufferCreateInfo bi = { .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = size, .usage = VK_BUFFER_USAGE_TRANSFER_DST_BIT };
	VkBuffer buf;
	if (vkCreateBuffer(vkDev, &bi, NULL, &buf) != VK_SUCCESS) return false;
	VkMemoryRequirements mr;
	vkGetBufferMemoryRequirements(vkDev, buf, &mr);
	VkMemoryAllocateInfo ai = { .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = mr.size, .memoryTypeIndex = vkMemType(mr.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) };
	VkDeviceMemory mem;
	vkAllocateMemory(vkDev, &ai, NULL, &mem);
	vkBindBufferMemory(vkDev, buf, mem, 0);
	vkResetCommandBuffer(vkCmd, 0);
	VkCommandBufferBeginInfo cbi = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO };
	vkBeginCommandBuffer(vkCmd, &cbi);
	VkImageMemoryBarrier b = {
		.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .srcAccessMask = 0, .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
		.oldLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR, .newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
		.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
		.image = vkSwapImages[vkLastIndex], .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
	};
	vkCmdPipelineBarrier(vkCmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 1, &b);
	VkBufferImageCopy c = { .imageSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 }, .imageExtent = { vkExtent.width, vkExtent.height, 1 } };
	vkCmdCopyImageToBuffer(vkCmd, vkSwapImages[vkLastIndex], VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buf, 1, &c);
	vkEndCommandBuffer(vkCmd);
	VkSubmitInfo si = { .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &vkCmd };
	vkResetFences(vkDev, 1, &vkFence);
	vkQueueSubmit(vkQueue, 1, &si, vkFence);
	vkWaitForFences(vkDev, 1, &vkFence, VK_TRUE, UINT64_MAX);
	void* p;
	vkMapMemory(vkDev, mem, 0, size, 0, &p);
	memcpy(out, p, (size_t) size);
	if (vkSwapFormat == VK_FORMAT_B8G8R8A8_UNORM) {
		for (size_t i = 0; i < (size_t) size; i += 4) { uint8_t t = out[i]; out[i] = out[i + 2]; out[i + 2] = t; }
	}
	vkUnmapMemory(vkDev, mem);
	vkDestroyBuffer(vkDev, buf, NULL);
	vkFreeMemory(vkDev, mem, NULL);
	return true;
}
#endif

#else
static bool vkWanted = false;
static int vkPresentPref = 0;
static bool vkWantPresentWait = false;
static bool vkWantPresentFence = false;
static char vkCachePath[512] = "";
static bool vkActive = false;
static bool vkAttach(void* win) { (void) win; return false; }
static void vkDetach(void) {}
static void vkShutdownAll(void) {}
static void vkPresent(bool newFrame, bool black) { (void) newFrame; (void) black; }
#endif

#endif
