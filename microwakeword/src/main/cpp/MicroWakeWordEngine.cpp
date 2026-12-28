#include "MicroWakeWordEngine.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <initializer_list>

#include "Logging.h"
#include "flatbuffers/flatbuffers.h"
#include "tensorflow/lite/micro/micro_interpreter.h"
#include "tensorflow/lite/micro/micro_mutable_op_resolver.h"
#include "tensorflow/lite/micro/micro_resource_variable.h"
#include "tensorflow/lite/schema/schema_generated.h"

static constexpr char LOG_TAG[] = "MicroWakeWordEngine";

MicroWakeWordEngine::MicroWakeWordEngine(
    const uint8_t* modelData,
    size_t modelSize,
    int sampleRate,
    int featureStepSizeMs,
    float probabilityCutoff,
    int slidingWindowSize
)
    : frontend_(sampleRate, static_cast<size_t>(std::max(1, featureStepSizeMs)))
    , probabilityCutoff_(static_cast<uint8_t>(std::max(0.0f, std::min(1.0f, probabilityCutoff)) * 255.0f))
    , slidingWindowSize_(std::max(1, slidingWindowSize))
    , recentProbabilities_(slidingWindowSize_, 0)
    , ignoreWindows_(-MIN_SLICES_BEFORE_DETECTION)
{
    if (slidingWindowSize <= 0) {
        LOGE(LOG_TAG, "Invalid slidingWindowSize: %d (must be > 0)", slidingWindowSize);
        return;
    }
    if (featureStepSizeMs <= 0) {
        LOGE(LOG_TAG, "Invalid featureStepSizeMs: %d (must be > 0)", featureStepSizeMs);
        return;
    }
    if (!frontend_.isInitialized()) {
        LOGE(LOG_TAG, "Frontend initialization failed");
        return;
    }

    // Copy model data so caller can free the original
    modelSize_ = modelSize;
    modelCopy_ = std::make_unique<uint8_t[]>(modelSize);
    std::memcpy(modelCopy_.get(), modelData, modelSize);

    if (!loadModel()) {
        return;
    }

    initialized_ = true;
}

bool MicroWakeWordEngine::registerOps() {
    // Operators matching ESPHome's streaming_model register_streaming_ops_
    if (opResolver_.AddCallOnce() != kTfLiteOk) return false;
    if (opResolver_.AddVarHandle() != kTfLiteOk) return false;
    if (opResolver_.AddReshape() != kTfLiteOk) return false;
    if (opResolver_.AddReadVariable() != kTfLiteOk) return false;
    if (opResolver_.AddStridedSlice() != kTfLiteOk) return false;
    if (opResolver_.AddConcatenation() != kTfLiteOk) return false;
    if (opResolver_.AddAssignVariable() != kTfLiteOk) return false;
    if (opResolver_.AddConv2D() != kTfLiteOk) return false;
    if (opResolver_.AddMul() != kTfLiteOk) return false;
    if (opResolver_.AddAdd() != kTfLiteOk) return false;
    if (opResolver_.AddMean() != kTfLiteOk) return false;
    if (opResolver_.AddFullyConnected() != kTfLiteOk) return false;
    if (opResolver_.AddLogistic() != kTfLiteOk) return false;
    if (opResolver_.AddQuantize() != kTfLiteOk) return false;
    if (opResolver_.AddDepthwiseConv2D() != kTfLiteOk) return false;
    if (opResolver_.AddAveragePool2D() != kTfLiteOk) return false;
    if (opResolver_.AddMaxPool2D() != kTfLiteOk) return false;
    if (opResolver_.AddPad() != kTfLiteOk) return false;
    if (opResolver_.AddPack() != kTfLiteOk) return false;
    if (opResolver_.AddSplitV() != kTfLiteOk) return false;
    return true;
}

// Returns true if every index in the list is a tensor of the subgraph. -1 marks an optional tensor
// that is not set, which is allowed only in operator inputs and outputs.
static bool areTensorIndicesValid(const flatbuffers::Vector<int32_t>* indices, uint32_t tensorCount,
                                  bool allowOptional) {
    if (indices == nullptr) return false;
    for (int32_t index : *indices) {
        if (allowOptional && index == -1) continue;
        if (index < 0 || static_cast<uint32_t>(index) >= tensorCount) return false;
    }
    return true;
}

// CALL_ONCE runs another subgraph to initialize the model. TFLite Micro runs the target before it marks
// the operator as done, so a target that leads back to the same subgraph recurses until the native stack
// overflows. The converter puts the initialization subgraph after the subgraph that calls it, so only a
// later subgraph is accepted. This also prevents all cycles. Call after the opcode index is checked.
static bool isCallOnceTargetValid(const tflite::Model* model, const tflite::Operator* op,
                                  uint32_t subgraphIndex, uint32_t subgraphCount) {
    const tflite::OperatorCode* opcode = model->operator_codes()->Get(op->opcode_index());
    if (opcode == nullptr) return false;
    // Same as tflite::GetBuiltinCode: old models set only the deprecated field
    const int32_t code = std::max<int32_t>(opcode->builtin_code(), opcode->deprecated_builtin_code());
    if (code != tflite::BuiltinOperator_CALL_ONCE) return true;

    const tflite::CallOnceOptions* options = op->builtin_options_as_CallOnceOptions();
    if (options == nullptr) return false;
    const int32_t target = options->init_subgraph_index();
    return target > static_cast<int32_t>(subgraphIndex) && static_cast<uint32_t>(target) < subgraphCount;
}

// Size in bytes of one element, or 0 if the engine does not support constants of this type.
static size_t constantElementSize(tflite::TensorType type) {
    switch (type) {
        case tflite::TensorType_INT8:
        case tflite::TensorType_UINT8:
        case tflite::TensorType_BOOL:
            return 1;
        case tflite::TensorType_INT16:
        case tflite::TensorType_FLOAT16:
            return 2;
        case tflite::TensorType_INT32:
        case tflite::TensorType_FLOAT32:
            return 4;
        case tflite::TensorType_INT64:
        case tflite::TensorType_FLOAT64:
            return 8;
        default:
            return 0;
    }
}

// TFLite Micro uses the model data of a constant tensor in place and the kernels read as many elements
// as the shape gives. Data shorter than the shape would make them read outside the model.
static bool isConstantDataLongEnough(const tflite::Tensor* tensor, const tflite::Buffer* buffer) {
    if (buffer == nullptr || buffer->data() == nullptr || buffer->data()->size() == 0) return true;

    const size_t elementSize = constantElementSize(tensor->type());
    if (elementSize == 0) return false;
    // A tensor without a shape is a scalar. The limit keeps the product from overflowing.
    uint64_t requiredBytes = elementSize;
    if (tensor->shape() != nullptr) {
        const uint64_t bufferSize = buffer->data()->size();
        for (int32_t dimension : *tensor->shape()) {
            if (dimension < 0) return false;
            if (dimension == 0) return true;
            // Checked before the multiplication, so it cannot overflow
            if (requiredBytes > bufferSize / static_cast<uint64_t>(dimension)) return false;
            requiredBytes *= static_cast<uint64_t>(dimension);
        }
    }
    return requiredBytes <= buffer->data()->size();
}

// The flatbuffer verifier does not check the indices between the tables, but the TFLite Micro allocator
// uses them without a bounds check. An index out of range would read outside the model and can crash the app.
static bool hasValidIndices(const tflite::Model* model) {
    const uint32_t bufferCount = model->buffers()->size();
    const uint32_t opcodeCount = model->operator_codes()->size();
    const uint32_t subgraphCount = model->subgraphs()->size();
    for (uint32_t subgraphIndex = 0; subgraphIndex < subgraphCount; ++subgraphIndex) {
        const tflite::SubGraph* subgraph = model->subgraphs()->Get(subgraphIndex);
        const uint32_t tensorCount = subgraph->tensors()->size();
        for (const tflite::Tensor* tensor : *subgraph->tensors()) {
            if (tensor == nullptr || tensor->buffer() >= bufferCount) {
                LOGE(LOG_TAG, "Model has a tensor with an invalid buffer index");
                return false;
            }
            if (!isConstantDataLongEnough(tensor, model->buffers()->Get(tensor->buffer()))) {
                LOGE(LOG_TAG, "Model has a constant tensor with less data than its shape needs");
                return false;
            }
        }
        if (!areTensorIndicesValid(subgraph->inputs(), tensorCount, false) ||
            !areTensorIndicesValid(subgraph->outputs(), tensorCount, false)) {
            LOGE(LOG_TAG, "Model has a subgraph input or output with an invalid tensor index");
            return false;
        }
        for (const tflite::Operator* op : *subgraph->operators()) {
            if (op == nullptr || op->opcode_index() >= opcodeCount ||
                !areTensorIndicesValid(op->inputs(), tensorCount, true) ||
                !areTensorIndicesValid(op->outputs(), tensorCount, true) ||
                (op->intermediates() != nullptr &&
                 !areTensorIndicesValid(op->intermediates(), tensorCount, false))) {
                LOGE(LOG_TAG, "Model has an operator with an invalid operator code or tensor index");
                return false;
            }
            if (!isCallOnceTargetValid(model, op, subgraphIndex, subgraphCount)) {
                LOGE(LOG_TAG, "Model has a CALL_ONCE operator with an invalid or recursive subgraph");
                return false;
            }
        }
    }
    return true;
}

// The flatbuffer verifier accepts a model without these optional schema fields, but the TFLite Micro
// allocator reads them without a null check. A model without them would crash the app.
static bool hasRequiredGraphStructure(const tflite::Model* model) {
    if (model->operator_codes() == nullptr || model->buffers() == nullptr) {
        LOGE(LOG_TAG, "Model has no operator codes or buffers");
        return false;
    }
    const auto* subgraphs = model->subgraphs();
    if (subgraphs == nullptr || subgraphs->size() == 0) {
        LOGE(LOG_TAG, "Model has no subgraphs");
        return false;
    }
    for (const tflite::SubGraph* subgraph : *subgraphs) {
        if (subgraph == nullptr || subgraph->tensors() == nullptr || subgraph->inputs() == nullptr ||
            subgraph->outputs() == nullptr || subgraph->operators() == nullptr) {
            LOGE(LOG_TAG, "Model has a subgraph without tensors, inputs, outputs or operators");
            return false;
        }
    }
    const tflite::SubGraph* mainGraph = subgraphs->Get(0);
    if (mainGraph->inputs()->size() == 0 || mainGraph->outputs()->size() == 0) {
        LOGE(LOG_TAG, "Model has no input or output tensor");
        return false;
    }
    if (!hasValidIndices(model)) {
        return false;
    }
    // The engine writes the input and reads the output. TFLite Micro uses the model data of a constant
    // tensor in place, so a constant input or output would make the engine write outside the model.
    for (const auto* indices : {mainGraph->inputs(), mainGraph->outputs()}) {
        for (int32_t index : *indices) {
            const tflite::Tensor* tensor = mainGraph->tensors()->Get(index);
            // The engine reads the input and output shape
            if (tensor->shape() == nullptr) {
                LOGE(LOG_TAG, "Model input or output tensor has no shape");
                return false;
            }
            const tflite::Buffer* buffer = model->buffers()->Get(tensor->buffer());
            if (buffer != nullptr && buffer->data() != nullptr && buffer->data()->size() > 0) {
                LOGE(LOG_TAG, "Model input or output tensor is a constant");
                return false;
            }
        }
    }
    return true;
}

bool MicroWakeWordEngine::loadModel() {
    if (!registerOps()) {
        LOGE(LOG_TAG, "Failed to register TFLite operators");
        return false;
    }

    // Verify the flatbuffer is a valid TFLite model before parsing
    flatbuffers::Verifier verifier(modelCopy_.get(), modelSize_);
    if (!tflite::VerifyModelBuffer(verifier)) {
        LOGE(LOG_TAG, "Invalid TFLite model flatbuffer");
        return false;
    }

    const tflite::Model* model = tflite::GetModel(modelCopy_.get());
    if (model == nullptr) {
        LOGE(LOG_TAG, "Failed to parse TFLite model");
        return false;
    }
    if (!hasRequiredGraphStructure(model)) {
        return false;
    }

    std::unique_ptr<tflite::MicroInterpreter> interpreter;
    for (size_t arenaSize = MIN_TENSOR_ARENA_SIZE;
         interpreter == nullptr && arenaSize <= MAX_TENSOR_ARENA_SIZE;
         arenaSize *= 2) {
        interpreter = createInterpreter(model, arenaSize);
    }
    if (interpreter == nullptr) {
        tensorArena_.clear();
        tensorArena_.shrink_to_fit();
        LOGE(LOG_TAG, "Failed to create the interpreter with any tensor arena size up to %zu bytes",
             MAX_TENSOR_ARENA_SIZE);
        return false;
    }

    // Validate and read input tensor properties
    TfLiteTensor* input = interpreter->input(0);
    if (input == nullptr) {
        LOGE(LOG_TAG, "Model input tensor is null");
        return false;
    }
    if (input->dims == nullptr) {
        LOGE(LOG_TAG, "Model input tensor has no shape");
        return false;
    }
    if (input->dims->size != 3) {
        LOGE(LOG_TAG, "Model input tensor has wrong rank (expected 3, got %d)", input->dims->size);
        return false;
    }
    if (input->dims->data[0] != 1 || input->dims->data[2] != PREPROCESSOR_FEATURE_SIZE) {
        LOGE(LOG_TAG, "Model input tensor has unexpected dimensions (expected [1, stride, %zu], got [%d, %d, %d])",
             PREPROCESSOR_FEATURE_SIZE,
             input->dims->data[0], input->dims->data[1], input->dims->data[2]);
        return false;
    }
    if (input->type != kTfLiteInt8) {
        LOGE(LOG_TAG, "Model input tensor is not int8");
        return false;
    }

    // Read stride from model (dimension 1 of input tensor). A stride that is not positive
    // makes the stride arithmetic in processAudio divide by zero.
    if (input->dims->data[1] <= 0) {
        LOGE(LOG_TAG, "Model input tensor has an invalid stride (%d)", input->dims->data[1]);
        return false;
    }
    stride_ = input->dims->data[1];

    // Read input quantization parameters. The engine divides the features by the scale, so it must be
    // a finite number greater than 0.
    const auto* params = input->quantization.type == kTfLiteAffineQuantization
        ? static_cast<const TfLiteAffineQuantization*>(input->quantization.params)
        : nullptr;
    if (params == nullptr || params->scale == nullptr || params->zero_point == nullptr ||
        params->scale->size < 1 || params->zero_point->size < 1 ||
        !std::isfinite(params->scale->data[0]) || params->scale->data[0] <= 0.0f ||
        params->zero_point->data[0] < -128 || params->zero_point->data[0] > 127) {
        LOGE(LOG_TAG, "Model input tensor has invalid quantization parameters");
        return false;
    }
    inputScale_ = params->scale->data[0];
    inputZeroPoint_ = params->zero_point->data[0];

    // Validate output tensor
    TfLiteTensor* output = interpreter->output(0);
    if (output == nullptr) {
        LOGE(LOG_TAG, "Model output tensor is null");
        return false;
    }
    if (output->dims == nullptr) {
        LOGE(LOG_TAG, "Model output tensor has no shape");
        return false;
    }
    if (output->dims->size != 2) {
        LOGE(LOG_TAG, "Model output tensor has wrong rank (expected 2, got %d)", output->dims->size);
        return false;
    }
    if (output->dims->data[0] != 1 || output->dims->data[1] != 1) {
        LOGE(LOG_TAG, "Model output tensor has unexpected dimensions (expected [1, 1], got [%d, %d])",
             output->dims->data[0], output->dims->data[1]);
        return false;
    }
    if (output->type != kTfLiteUInt8) {
        LOGE(LOG_TAG, "Model output tensor is not uint8");
        return false;
    }

    interpreter_ = std::move(interpreter);

    LOGD(LOG_TAG, "Engine initialized: stride=%d, inputScale=%.6f, inputZeroPoint=%d, arena=%zu bytes",
         stride_, inputScale_, inputZeroPoint_, tensorArena_.size());

    return true;
}

std::unique_ptr<tflite::MicroInterpreter> MicroWakeWordEngine::createInterpreter(
    const tflite::Model* model,
    size_t arenaSize
) {
    // Start every attempt from clean arenas. Both MicroAllocator and MicroResourceVariables are
    // placement-allocated into varArena_, so they do not require explicit deallocation.
    varArena_.fill(0);
    auto* microAllocator = tflite::MicroAllocator::Create(varArena_.data(), VARIABLE_ARENA_SIZE);
    if (microAllocator == nullptr) {
        LOGE(LOG_TAG, "Could not create MicroAllocator for variable arena");
        return nullptr;
    }
    // 20 is the max number of resource variable slots, matching ESPHome's hardcoded value
    auto* resourceVariables = tflite::MicroResourceVariables::Create(microAllocator, 20);
    if (resourceVariables == nullptr) {
        LOGE(LOG_TAG, "Could not create MicroResourceVariables");
        return nullptr;
    }

    tensorArena_.assign(arenaSize, 0);
    auto interpreter = std::make_unique<tflite::MicroInterpreter>(
        model, opResolver_, tensorArena_.data(), tensorArena_.size(), resourceVariables
    );
    if (interpreter->AllocateTensors() != kTfLiteOk) {
        LOGD(LOG_TAG, "Model does not fit in a %zu byte tensor arena", arenaSize);
        return nullptr;
    }
    return interpreter;
}

bool MicroWakeWordEngine::processAudio(const int16_t* samples, size_t numSamples) {
    if (!initialized_) return false;

    auto features = frontend_.processSamples(samples, numSamples);

    for (auto& frame : features) {
        // Convert float features to int8 using input quantization parameters
        int8_t quantizedFeatures[PREPROCESSOR_FEATURE_SIZE]{};
        for (size_t index = 0; index < PREPROCESSOR_FEATURE_SIZE && index < frame.size(); index++) {
            float quantized = (frame[index] / inputScale_) + static_cast<float>(inputZeroPoint_);
            // Clamp before the conversion: converting a float out of the int range is undefined
            quantized = std::max(-128.0f, std::min(127.0f, std::round(quantized)));
            quantizedFeatures[index] = static_cast<int8_t>(quantized);
        }

        if (processFeatureFrame(quantizedFeatures)) {
            return true;
        }
    }

    return false;
}

bool MicroWakeWordEngine::processFeatureFrame(const int8_t* features) {
    TfLiteTensor* input = interpreter_->input(0);
    if (input == nullptr) return false;

    // Place features at the current stride position in the input tensor
    // (matches ESPHome's stride-based accumulation)
    currentStrideStep_ = currentStrideStep_ % stride_;
    std::memcpy(
        tflite::GetTensorData<int8_t>(input) + PREPROCESSOR_FEATURE_SIZE * currentStrideStep_,
        features, PREPROCESSOR_FEATURE_SIZE
    );
    ++currentStrideStep_;

    if (currentStrideStep_ < stride_) {
        return false;  // Not enough frames accumulated yet
    }

    // Run inference
    if (interpreter_->Invoke() != kTfLiteOk) {
        LOGE(LOG_TAG, "TFLite inference failed");
        return false;
    }

    // Read output probability (uint8)
    TfLiteTensor* output = interpreter_->output(0);
    if (output == nullptr) {
        LOGE(LOG_TAG, "Model output tensor is null after inference, skipping");
        return false;
    }
    uint8_t probability = output->data.uint8[0];
    ++successfulInferenceCount_;

    // Update sliding window
    ++lastNIndex_;
    if (lastNIndex_ == slidingWindowSize_) {
        lastNIndex_ = 0;
    }
    recentProbabilities_[lastNIndex_] = probability;

    // Only increment ignore windows when below cutoff (cool-off from previous detection)
    if (probability < probabilityCutoff_) {
        ignoreWindows_ = std::min(ignoreWindows_ + 1, 0);
    }

    // Check for detection
    if (checkDetection()) {
        LOGI(LOG_TAG, "Wake word detected");
        resetDetectionState();
        return true;
    }

    return false;
}

bool MicroWakeWordEngine::checkDetection() const {
    // Don't detect during ignore window (cool-off period)
    if (ignoreWindows_ < 0) return false;

    // Compute sum of recent probabilities (matching ESPHome's determine_detected)
    uint32_t sum = 0;
    for (auto prob : recentProbabilities_) {
        sum += prob;
    }

    // Detection threshold: sum > cutoff * window_size
    return sum > static_cast<uint32_t>(probabilityCutoff_) * static_cast<uint32_t>(slidingWindowSize_);
}

void MicroWakeWordEngine::resetDetectionState() {
    std::fill(recentProbabilities_.begin(), recentProbabilities_.end(), static_cast<uint8_t>(0));
    ignoreWindows_ = -MIN_SLICES_BEFORE_DETECTION;
    lastNIndex_ = 0;
}

void MicroWakeWordEngine::reset() {
    resetDetectionState();
    currentStrideStep_ = 0;
    frontend_.reset();
}
