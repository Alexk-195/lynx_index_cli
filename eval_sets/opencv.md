# lynx_index — Retrieval Eval Set (OpenCV, source `opencv`)

Source project: `opencv` (OpenCV repo indexed as source `opencv`).
Format: see `golden_answers.md`. Several acceptable files are listed in one cell separated by `;` (any hit counts).
Authored by sampling real files (see docs/evaluation.md), reading them, and writing the question an agent would ask
plus the 3-6 keywords it would type; no path hints.

Pairs 25-50 were added in ticket 2691 (seed `2691`, strata modules 14, samples 7, apps/platforms/hal 5; sampling is documented in `docs/evaluation.md`).

| # | Query | Keywords | Expected path | Note |
|---|-------|----------|---------------|------|
| 1 | How does OpenCV implement non-local means denoising with a template window and a search window for grayscale and multi-channel images? | fastNlMeansDenoising templateWindowSize searchWindowSize | `modules/photo/src/denoising.cpp` | fastNlMeansDenoising_ dispatch on channel count |
| 2 | Motion JPEG AVI video file reader that implements the VideoCapture backend without FFmpeg | MotionJpegCapture MJPEG AVI grabFrame | `modules/videoio/src/cap_mjpeg_decoder.cpp` | built-in MJPEG decoder |
| 3 | Where is the barcode detection step that finds candidate bar regions using an integral image of gradients? | barcode Detect integral gradient | `modules/objdetect/src/barcode_detector/bardetect.cpp` | cv::barcode Detect |
| 4 | OpenCL implementation of the softmax layer for the DNN module with a configurable axis and optional log-softmax | OCL4DNNSoftmax softmax log_softmax axis | `modules/dnn/src/ocl4dnn/src/ocl4dnn_softmax.cpp` | ocl4dnn softmax |
| 5 | SSD prior box generation layer producing default boxes with min/max sizes, aspect ratios and variances | PriorBoxLayer prior box aspect ratio variance | `modules/dnn/src/layers/prior_box_layer.cpp` | PriorBoxLayerImpl |
| 6 | Tool code converting old-format Haar cascade classifier files to the new format | haar cascade convert HaarFeature | `modules/objdetect/src/cascadedetect_convert.cpp` | haar_cvt namespace |
| 7 | Base64 encoding table and encoder used when writing binary arrays into FileStorage | base64 encoder FileStorage base64_mapping | `modules/core/src/persistence_base64_encoding.hpp` | base64 namespace |
| 8 | CUDA kernel declarations for elementwise max, min, sum, product and division of two tensors in the DNN CUDA backend | eltwise_max_2 eltwise_sum_2 cuda4dnn kernels | `modules/dnn/src/cuda4dnn/kernels/eltwise_ops.hpp` | templates over tensor spans |
| 9 | Enum of hardware acceleration types such as DX11 and VAAPI plus a device descriptor for the oneVPL streaming source in G-API | AccelType DX11 VAAPI onevpl Device | `modules/gapi/include/opencv2/gapi/streaming/onevpl/accel_types.hpp` | wip::onevpl |
| 10 | Public header for writing a G-API kernel implemented with the PlaidML backend | plaidml gapi kernel GPlaidMLKernel | `modules/gapi/include/opencv2/gapi/plaidml/gplaidmlkernel.hpp` | PlaidML backend kernel API |
| 11 | SIMD implementation of RGB/BGR to HSV and HLS colour conversion for cvtColor | HSV HLS conversion simd | `modules/imgproc/src/color_hsv.simd.hpp`; `modules/imgproc/src/color_hsv.dispatch.cpp` | two files legitimately implement HSV conversion: simd kernels and dispatcher; first keywords (HSV2RGB BGR2HSV HLS simd cvtColor) missed top-20, retry with plain words found them |
| 12 | Python helper that runs OpenCV tests on an Android device by installing an APK | android apk adb test runner ApkInfo | `modules/ts/misc/run_android.py` | helper for run.py |
| 13 | Script that collects and runs OpenCV accuracy and performance test executables for CI | run.py accuracy perf tests gtest_filter blacklist | `modules/ts/misc/run.py` | main test runner |
| 14 | Importer that reads Torch7 serialized .t7 models into the DNN module | torch importer t7 readTorchObject | `modules/dnn/src/torch/torch_importer.cpp` | torch_importer |
| 15 | Bilateral filter implementation with sigmaColor and sigmaSpace and dispatch to optimized versions | bilateralFilter sigmaColor sigmaSpace | `modules/imgproc/src/bilateral_filter.dispatch.cpp` | bilateral_filter.dispatch |
| 16 | Sub-pixel refinement of chessboard quad corners in calib3d | find4QuadCornerSubpix chessboard quad | `modules/calib3d/src/quadsubpix.cpp` | first keywords (quad subpixel chessboard corner refine) missed top-20; retry with the API name found it |
| 17 | Java Swing tutorial demo of the Harris corner detector with a threshold slider | CornerHarris Harris corner slider JSlider Java | `samples/java/tutorial_code/TrackingMotion/harris_detector/CornerHarrisDemo.java` | Java tutorial sample |
| 18 | Java tutorial demo that finds contours on a Canny edge image and draws them with random colours and a threshold slider | findContours Canny drawContours slider Java | `samples/java/tutorial_code/ShapeDescriptors/find_contours/FindContoursDemo.java` | Java tutorial sample |
| 19 | CUDA cascade classifier sample comparing GPU and CPU face detection from image, video or camera | cascadeclassifier cuda gpu face detection CascadeClassifier | `samples/gpu/cascadeclassifier.cpp` | cv::cuda sample |
| 20 | Android tutorial activity that shows a minimal camera preview with OpenCV | Tutorial1Activity CameraActivity camera preview OpenCVLoader | `samples/android/tutorial-1-camerapreview/src/org/opencv/samples/tutorial1/Tutorial1Activity.java` | Android sample |
| 21 | G-API compiler helper that detects cycles in the graph during compilation passes | gapi checkCycle graph traverse visiting | `modules/gapi/src/compiler/passes/helpers.cpp` | Cycles::checkCycle |
| 22 | Header describing G-API MediaFrame, an abstraction over frames with adapters for backends | MediaFrame IAdapter gapi media | `modules/gapi/include/opencv2/gapi/media.hpp` | MediaFrame |
| 23 | Header for the G-API Fluid backend kernel interface with border and window handling | fluid gapi kernel GFluidKernel border | `modules/gapi/include/opencv2/gapi/fluid/gfluidkernel.hpp` | fluid kernels |
| 24 | Colour conversion helper functions classifying conversion codes as HSV, Lab or YUV variants | isHSV isLab color conversion code | `modules/imgproc/src/color.hpp` | color helper functions |
| 25 | OpenCL kernel for the Laplacian filter with a 5x5 kernel and several border extrapolation modes | laplacian5 EXTRAPOLATE BORDER_REFLECT sumConvert | `modules/imgproc/src/opencl/laplacian5.cl` | |
| 26 | DNN layer that implements ScatterND with a reduction of none, add, mul, max or min | ScatterNDLayerImpl REDUCTION scatterND reduction | `modules/dnn/src/layers/scatterND_layer.cpp` | |
| 27 | Locality sensitive hashing table with buckets and bucket statistics for FLANN nearest neighbour search | LshTable LshStats Bucket BucketKey lsh | `modules/flann/include/opencv2/flann/lsh_table.h` | |
| 28 | ASIFT affine invariant feature detector that simulates tilt and rotation views of the image | AffineFeature_Impl tilt rotate detectAndCompute | `modules/features2d/src/affine_feature.cpp` | |
| 29 | Randomized k-d tree forest index for approximate nearest neighbor search in FLANN | KDTreeIndex KDTreeIndexParams trees cvflann | `modules/flann/include/opencv2/flann/kdtree_index.h` | |
| 30 | OpenCL kernel computing KAZE upright descriptors from Gaussian weighted derivative samples | KAZE_compute_upright_descriptor_64 descriptors gaussian keypoints | `modules/features2d/src/opencl/kaze.cl` | |
| 31 | Template matching with OpenCL and FFT based cross correlation for the normalized methods | matchTemplate crossCorr TM_CCORR_NORMED sumTemplate | `modules/imgproc/src/templmatch.cpp` | |
| 32 | Parser of EXIF metadata in JPEG files to find the image orientation | ExifReader exif orientation parseExif | `modules/imgcodecs/src/exif.cpp` | |
| 33 | Serialize and deserialize a G-API computation graph into a vector of bytes | serialize deserialize GComputation gapi s11n | `modules/gapi/include/opencv2/gapi/s11n.hpp` | |
| 34 | CUDA helper that prints the attributes of a kernel function such as registers and shared memory size | printFuncAttrib cudaFuncGetAttributes numRegs sharedSizeBytes | `modules/core/include/opencv2/core/cuda/funcattrib.hpp` | |
| 35 | Interface of the oneVPL streaming data provider and its exception types | IDataProvider DataProviderException onevpl mfx_bitstream | `modules/gapi/include/opencv2/gapi/streaming/onevpl/data_provider_interface.hpp` | |
| 36 | OpenCL softmax forward kernel using sub-group reductions on Intel GPUs in the DNN module | softmax_forward_slm sub_group_reduce_max cl_intel_subgroups softmax | `modules/dnn/src/opencl/softmax_loss.cl` | |
| 37 | Video capture backend for uEye industrial cameras with double buffered image memory | VideoCapture_uEye is_InitCamera image_buffer uEye | `modules/videoio/src/cap_ueye.cpp` | |
| 38 | USB vendor and product ids of Orbbec depth cameras and the stream channel interface | OBSENSOR_CAM_VID OBSENSOR_GEMINI2_PID StreamType FrameFormat | `modules/videoio/src/cap_obsensor/obsensor_stream_channel_interface.hpp` | |
| 39 | Sample that tracks an object in a video with the NanoTrack neural tracker using ONNX backbone and head models | TrackerNano backbone headneck nanotrack | `samples/dnn/nanotrack_tracker.cpp` | |
| 40 | Python evaluator that computes the top-5 classification accuracy of a model over a list of images | ClsAccEvaluation get_correct_answers argsort img_classes | `samples/dnn/dnn_model_runner/dnn_conversion/common/evaluation/classification/cls_accuracy_evaluator.py` | |
| 41 | Windows Phone sample that applies gray, Canny and sepia filters to a camera frame | ApplySepiaFilter ApplyCannyFilter ApplyGrayFilter Direct3DInterop | `samples/wp8/OcvRotatingCube/PhoneXamlDirect3DApp1/PhoneXamlDirect3DApp1Comp/Direct3DInterop.cpp` | |
| 42 | Java Swing demo with sliders to change contrast, brightness and gamma of an image | ChangingContrastBrightnessImage alpha beta gamma JSlider | `samples/java/tutorial_code/ImgProc/changing_contrast_brightness_image/ChangingContrastBrightnessImageDemo.java` | |
| 43 | Java demo of the Canny edge detector with a low threshold slider | CannyDetectorDemo lowThresh Canny JSlider | `samples/java/tutorial_code/ImgTrans/canny_detector/CannyDetectorDemo.java` | |
| 44 | Java program that reads alpha and beta from the console and applies a linear contrast and brightness change pixel by pixel | BasicLinearTransforms alpha beta saturate | `samples/java/tutorial_code/ImgProc/changing_contrast_brightness_image/BasicLinearTransformsDemo.java` | |
| 45 | Sample that estimates the essential matrix, reconstructs 3D points and fits planes, reporting the epipolar line error | findEssentialMat getError2EpipLines getPlanes essential_mat_reconstr | `samples/cpp/essential_mat_reconstr.cpp` | |
| 46 | Script that builds OpenCV.framework for macOS with xcodebuild | OSXBuilder xcodebuild MACOSX_DEPLOYMENT_TARGET getBuildCommand | `platforms/osx/build_framework.py` | |
| 47 | RISC-V vector helpers that define custom absolute value and absolute difference intrinsics | __riscv_vabs __riscv_vabd rvv_hal common | `hal/riscv-rvv/src/core/common.hpp` | |
| 48 | NEON implementation of the dot product of two 8-bit images in the Carotene HAL | dotProduct CAROTENE_NEON DOT_UINT_BLOCKSIZE | `hal/carotene/src/dot_product.cpp` | |
| 49 | Cholesky decomposition and solve implemented with RISC-V vector intrinsics | Cholesky rvv_hal vfmacc RVV_T | `hal/riscv-rvv/src/core/cholesky.cpp` | |
| 50 | RISC-V vector HAL implementation of the L1, L2 and infinity norm | NormInf_RVV NormL1_RVV NormL2_RVV rvv_hal | `hal/riscv-rvv/src/core/norm.cpp` | |
