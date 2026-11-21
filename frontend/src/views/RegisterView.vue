<template>
  <div class="auth-page">
    <div class="glow glow-a"></div>
    <div class="glow glow-b"></div>
    <div class="auth-panel">
      <div class="auth-brand">
        <div class="auth-logo">
          <el-icon :size="26" color="#faf9f5"><Lock /></el-icon>
        </div>
        <h1>注册账号</h1>
        <p>加入 Cyber<em>RAG</em>, 开启网络安全智能问答</p>
      </div>
      <el-form ref="formRef" :model="form" :rules="rules" size="large" @keyup.enter="onSubmit">
        <el-form-item prop="username">
          <el-input v-model="form.username" placeholder="用户名(字母/数字/下划线)" :prefix-icon="User" />
        </el-form-item>
        <el-form-item prop="nickname">
          <el-input v-model="form.nickname" placeholder="昵称" :prefix-icon="Avatar" />
        </el-form-item>
        <el-form-item prop="email">
          <el-input v-model="form.email" placeholder="邮箱(选填)" :prefix-icon="Message" />
        </el-form-item>
        <el-form-item prop="password">
          <el-input v-model="form.password" type="password" placeholder="密码(至少6位)" :prefix-icon="Lock" show-password />
        </el-form-item>
        <el-form-item prop="confirm">
          <el-input v-model="form.confirm" type="password" placeholder="确认密码" :prefix-icon="Lock" show-password />
        </el-form-item>
        <el-button class="submit-btn" type="primary" :loading="loading" @click="onSubmit">
          注 册
        </el-button>
        <div class="auth-links">
          <router-link to="/login">已有账号? 返回登录</router-link>
        </div>
      </el-form>
    </div>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { User, Lock, Avatar, Message } from '@element-plus/icons-vue'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const userStore = useUserStore()
const formRef = ref()
const loading = ref(false)

const form = reactive({
  username: '',
  nickname: '',
  email: '',
  password: '',
  confirm: '',
})

const rules = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { pattern: /^[a-zA-Z0-9_]{3,30}$/, message: '仅字母/数字/下划线, 3-30 位', trigger: 'blur' },
  ],
  nickname: [{ required: true, message: '请输入昵称', trigger: 'blur' }],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, max: 64, message: '密码长度 6-64 位', trigger: 'blur' },
  ],
  confirm: [
    {
      validator: (_r: unknown, value: string, cb: (e?: Error) => void) => {
        if (value !== form.password) cb(new Error('两次密码不一致'))
        else cb()
      },
      trigger: 'blur',
    },
  ],
}

async function onSubmit() {
  await formRef.value?.validate()
  loading.value = true
  try {
    await userStore.doRegister({
      username: form.username,
      password: form.password,
      nickname: form.nickname,
      email: form.email || undefined,
    })
    ElMessage.success('注册成功, 已自动登录')
    router.push('/command')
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
  background: radial-gradient(circle, rgba(217, 119, 87, 0.22), transparent 65%);
  animation: breathe 9s ease-in-out infinite;
}
.glow-b {
  width: 560px;
  height: 560px;
  left: -160px;
  bottom: -200px;
  background: radial-gradient(circle, rgba(192, 138, 30, 0.14), transparent 65%);
  animation: breathe 11s ease-in-out infinite reverse;
}
@keyframes breathe {
  0%, 100% { opacity: 0.85; transform: scale(1); }
  50% { opacity: 1; transform: scale(1.06); }
}
.auth-panel {
  width: 410px;
  padding: 40px 40px 26px;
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
  margin-bottom: 26px;
}
.auth-logo {
  width: 52px;
  height: 52px;
  margin: 0 auto 14px;
  border-radius: 16px;
  display: grid;
  place-items: center;
  background: linear-gradient(135deg, #d97757, #c0563b);
  box-shadow: 0 6px 20px rgba(217, 119, 87, 0.35);
}
.auth-brand h1 {
  margin: 0 0 6px;
  font-size: 28px;
  font-family: var(--font-serif);
  font-weight: 600;
  letter-spacing: 0.4px;
  color: var(--text-primary);
}
.auth-brand p {
  margin: 0;
  color: var(--text-secondary);
  font-size: 13px;
}
.auth-brand p em {
  font-style: italic;
  color: var(--accent-strong);
}
.submit-btn {
  width: 100%;
  height: 44px;
  font-size: 15px;
  letter-spacing: 4px;
  border-radius: 11px;
}
.auth-links {
  margin-top: 14px;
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

@media (max-width: 520px) {
  .auth-page {
    align-items: flex-start;
    overflow-y: auto;
    padding: 28px 14px;
  }
  .auth-panel {
    width: min(100%, 410px);
    padding: 32px 22px 24px;
    border-radius: 16px;
  }
}
</style>
