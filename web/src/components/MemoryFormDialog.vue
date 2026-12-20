<template>
  <el-dialog
    :model-value="modelValue"
    :title="mode === 'edit' ? '编辑记忆' : '手动新增记忆'"
    width="min(520px, 92vw)"
    destroy-on-close
    @update:model-value="onVisibleChange"
  >
    <el-form label-position="top" class="memory-form" @submit.prevent>
      <el-form-item label="联系人">
        <div class="memory-contact">{{ contactName }}</div>
      </el-form-item>

      <el-form-item label="类别" required>
        <el-select v-model="category" class="field-full" placeholder="选择记忆类别" aria-label="记忆类别">
          <el-option
            v-for="cat in MEMORY_CATEGORIES"
            :key="cat.key"
            :label="cat.label"
            :value="cat.key"
          />
        </el-select>
      </el-form-item>

      <el-form-item label="记忆内容" required>
        <el-input
          v-model="content"
          type="textarea"
          :rows="4"
          maxlength="1000"
          show-word-limit
          placeholder="用一句完整的话描述要记住的事，例如：苏晚晴喜欢清汤锅，但不能吃辣。"
          @input="formError = ''"
        />
      </el-form-item>

      <el-form-item label="事件时间（可选）">
        <el-date-picker
          v-model="eventTime"
          type="datetime"
          format="YYYY-MM-DD HH:mm"
          value-format="YYYY-MM-DDTHH:mm:ss"
          placeholder="选择事情发生或计划的时间（北京时间）"
          clearable
          class="field-full"
        />
        <p class="form-hint">表示事情发生或计划发生的时间；不明确就留空，不要猜。</p>
      </el-form-item>
    </el-form>

    <p class="form-hint memory-scope">
      {{ mode === 'edit' ? `将修改「${contactName}」的这条记忆；旧原文引用仍会保留。` : `将添加到「${contactName}」的有效记忆中。` }}
    </p>
    <p v-if="formError" class="form-error" role="alert">{{ formError }}</p>

    <template #footer>
      <div class="dialog-foot">
        <el-button :disabled="submitting" @click="onVisibleChange(false)">取消</el-button>
        <el-button
          type="primary"
          :loading="submitting"
          :disabled="!canSubmit || submitting"
          @click="handleSubmit"
        >
          {{ mode === 'edit' ? '保存修改' : '添加记忆' }}
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  createMemory,
  updateMemory,
  type MemoryMutationResult,
} from '@/api/memories'
import type { Memory } from '@/stores/memories'
import { MEMORY_CATEGORIES } from '@/utils/presentation'

const props = defineProps<{
  modelValue: boolean
  mode: 'create' | 'edit'
  contactId: number
  contactName: string
  memory?: Memory | null
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'saved', result: MemoryMutationResult): void
}>()

const category = ref('preference')
const content = ref('')
const eventTime = ref('')
const formError = ref('')
const submitting = ref(false)

const canSubmit = computed(() => !!category.value && !!content.value.trim())

watch(
  () => props.modelValue,
  (visible) => {
    if (visible) resetForm()
  },
  { immediate: true }
)

function resetForm() {
  category.value = props.mode === 'edit' && props.memory ? props.memory.category : 'preference'
  content.value = props.mode === 'edit' && props.memory ? props.memory.content : ''
  eventTime.value = props.mode === 'edit' && props.memory ? toShanghaiInput(props.memory.eventTime) : ''
  formError.value = ''
  submitting.value = false
}

function onVisibleChange(value: boolean) {
  emit('update:modelValue', value)
}

async function handleSubmit() {
  if (!canSubmit.value || submitting.value) return
  submitting.value = true
  formError.value = ''
  const payload = {
    category: category.value,
    content: content.value.trim(),
    eventTime: fromShanghaiInput(eventTime.value),
  }
  try {
    const result = props.mode === 'edit' && props.memory
      ? await updateMemory(props.memory.id, payload)
      : await createMemory({ contactId: props.contactId, ...payload })
    emit('saved', result)
    emit('update:modelValue', false)
  } catch (e: any) {
    formError.value = e?.response?.data?.message || e?.message || '保存失败，请重试'
  } finally {
    submitting.value = false
  }
}

function toShanghaiInput(iso?: string | null): string {
  if (!iso) return ''
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return ''
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hourCycle: 'h23',
  }).formatToParts(d)
  const get = (type: string) => parts.find((part) => part.type === type)?.value || ''
  return `${get('year')}-${get('month')}-${get('day')}T${get('hour')}:${get('minute')}:${get('second')}`
}

function fromShanghaiInput(value: string): string | null {
  if (!value) return null
  const normalized = value.length === 16 ? `${value}:00` : value
  const d = new Date(`${normalized}+08:00`)
  if (Number.isNaN(d.getTime())) return null
  return d.toISOString()
}
</script>

<style scoped>
.memory-form :deep(.el-select),
.memory-form :deep(.el-date-editor) {
  width: 100%;
}

.memory-contact {
  font-size: 13px;
  font-weight: 550;
  color: var(--ink);
}

.form-hint {
  margin: 6px 0 0;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--faint);
}

.memory-scope {
  margin-top: 0;
}

.form-error {
  margin: 10px 0 0;
  padding: 8px 10px;
  border-radius: var(--r-sm);
  background: var(--danger-tint);
  color: var(--danger);
  font-size: 12px;
  line-height: 1.5;
}

.dialog-foot {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>
