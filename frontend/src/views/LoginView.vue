<template>
  <div class="auth-page">
    <!-- 暖色环境光 -->
    <div class="glow glow-a"></div>
    <div class="glow glow-b"></div>

    <div class="auth-panel">
      <div class="auth-brand">
        <div class="auth-logo">
          <el-icon :size="30" color="#faf9f5"><Lock /></el-icon>
        </div>
        <h1>Cyber<em>RAG</em></h1>
        <p>网络安全知识智能问答平台</p>
        <p class="auth-tagline">Retrieval · Reasoning · Evidence</p>
      </div>
      <el-form ref="formRef" :model="form" :rules="rules" size="large" @keyup.enter="onSubmit">
        <el-form-item prop="username">
          <el-input v-model="form.username" placeholder="用户名" :prefix-icon="User" autocomplete="username" />
        </el-form-item>
        <el-form-item prop="password">
          <el-input
            v-model="form.password"
            type="password"
            placeholder="密码"
            :prefix-icon="Lock"
            show-password
            autocomplete="current-password"
          />
        </el-form-item>
        <el-button class="submit-btn" type="primary" :loading="loading" @click="onSubmit">
          登 录
        </el-button>
        <div class="auth-links">
          <router-link to="/register">没有账号? 注册新用户</router-link>
        </div>
      </el-form>
      <el-alert type="info" :closable="false" class="demo-tip">
        <template #title>演示账号 admin / admin123（管理员）· user / user123（普通用户）</template>
      </el-alert>
    </div>

    <div class="auth-foot">Grounded Answers with Evidence · Every Claim Traceable</div>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { User, Lock } from '@element-plus/icons-vue'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()
const formRef = ref()
const loading = ref(false)

const form = reactive({ username: '', password: '' })
const rules = {
  username: [{ required: true, message: '请输入用户名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }],
}

async function onSubmit() {
  await formRef.value?.validate()
  loading.value = true
  try {
    await userStore.doLogin({ ...form })
    ElMessage.success('登录成功')
    router.push((route.query.redirect as string) || '/command')
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.auth-page {
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  position: relative;
  overflow: hidden;
  background: var(--bg-base);
  padding: 24px;
}
/* 环境光: 右上赤陶 / 左下琥珀, 大而柔 */
.glow {
  position: absolute;
  border-radius: 50%;
  filter: blur(80px);
  pointer-events: none;
}
.glow-a {
  width: 640px;
  height: 640px;
  right: -180px;
  top: -220px;
  background: radial-gradient(circle, rgba(217, 119, 87, 0.3), transparent 65%);
  animation: breathe 9s ease-in-out infinite;
}
.glow-b {
  width: 560px;
  height: 560px;
  left: -160px;
  bottom: -200px;
  background: radial-gradient(circle, rgba(192, 138, 30, 0.2), transparent 65%);
  animation: breathe 11s ease-in-out infinite reverse;
}
@keyframes breathe {
  0%, 100% { opacity: 0.85; transform: scale(1); }
  50% { opacity: 1; transform: scale(1.06); }
}

.auth-panel {
  width: 410px;
  padding: 44px 40px 30px;
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 20px;
  box-shadow: 0 2px 6px rgba(58, 52, 36, 0.04), 0 24px 64px rgba(58, 52, 36, 0.1);
  position: relative;
  z-index: 1;
  animation: panel-in 0.55s cubic-bezier(0.22, 0.8, 0.36, 1) both;
}
@keyframes panel-in {
  from {
    opacity: 0;
    transform: translateY(14px) scale(0.985);
  }
  to {
    opacity: 1;
    transform: none;
  }
}
.auth-brand {
  text-align: center;
  margin-bottom: 30px;
}
.auth-logo {
  width: 56px;
  height: 56px;
  margin: 0 auto 16px;
  border-radius: 17px;
  display: grid;
  place-items: center;
  background: linear-gradient(135deg, #d97757, #c0563b);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.32), inset 0 -6px 12px rgba(120, 40, 20, 0.18), 0 6px 20px rgba(217, 119, 87, 0.35);
}
.auth-brand h1 {
  margin: 0 0 8px;
  font-family: var(--font-serif);
  font-size: 34px;
  font-weight: 600;
  letter-spacing: 0.5px;
  color: var(--text-primary);
}
.auth-brand h1 em {
  font-style: italic;
  color: var(--accent-strong);
}
.auth-brand p {
  margin: 0;
  color: var(--text-secondary);
  font-size: 13.5px;
}
.auth-tagline {
  margin-top: 6px !important;
  font-size: 11px !important;
  letter-spacing: 2.2px;
  text-transform: uppercase;
  color: var(--text-faint) !important;
  font-family: var(--font-mono);
}
.submit-btn {
  width: 100%;
  margin-top: 6px;
  height: 44px;
  font-size: 15px;
  letter-spacing: 4px;
  border-radius: 11px;
}
.auth-links {
  margin-top: 16px;
  text-align: center;
  font-size: 13px;
}
.auth-links a {
  color: var(--accent-strong);
  text-decoration: none;
}
.auth-links a:hover {
  color: var(--accent-deep);
}
.demo-tip {
  margin-top: 18px;
  border-radius: 10px;
}
.demo-tip :deep(.el-alert__title) {
  font-size: 12.5px;
  line-height: 1.7;
  letter-spacing: 0.2px;
}
.auth-foot {
  position: absolute;
  bottom: 26px;
  left: 0;
  right: 0;
  text-align: center;
  font-family: var(--font-mono);
  font-size: 10.5px;
  letter-spacing: 2px;
  color: var(--text-secondary);
  text-transform: uppercase;
  z-index: 1;
}

@media (max-width: 520px) {
  .auth-page {
    align-items: flex-start;
    overflow-y: auto;
    padding: 28px 14px 72px;
  }
  .auth-panel {
    width: min(100%, 410px);
    padding: 34px 22px 24px;
    border-radius: 16px;
  }
  .auth-brand {
    margin-bottom: 24px;
  }
  .auth-brand h1 {
    font-size: 30px;
  }
  .auth-foot {
    bottom: 18px;
    padding: 0 14px;
    font-size: 9px;
    letter-spacing: 1.2px;
  }
}
</style>
