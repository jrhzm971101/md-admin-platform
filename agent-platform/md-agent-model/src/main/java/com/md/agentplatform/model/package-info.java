/**
 * Agent 平台模型层。
 *
 * <p>目录按“业务领域 + 模型用途”组织：
 *
 * <pre>
 * model
 * ├── {domain}/entity    数据库行模型
 * ├── {domain}/request   接口请求体
 * ├── {domain}/response  接口返回体
 * └── {domain}/model     稳定领域值对象和快照
 * </pre>
 *
 * <p>禁止 bootstrap/server 中的实现类型反向出现在本包。运行期可变对象（例如待确认队列项、
 * Spring Bean Catalog）仍留在 server，不为了“统一”而制造 model -> server 的循环依赖。
 */
package com.md.agentplatform.model;
