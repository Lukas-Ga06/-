import { useState } from 'react';
import { Alert, Button, Modal, Radio, Space, Upload } from 'antd';
import type { UploadFile } from 'antd';
import { UploadOutlined } from '@ant-design/icons';
import { getErrorStatus } from '../../api/client';
import { importFootprints } from '../../api/footprint';
import type { ImportMode, ImportReport } from '../../types/footprint';

/** 与后端 MAX_IMPORT_BYTES 同一口径：超限在 UI 侧先拦，不把 10MB 文件传上去再吃 400 */
export const MAX_IMPORT_BYTES = 10 * 1024 * 1024;

const MODE_OPTIONS: { value: ImportMode; label: string; hint: string }[] = [
  {
    value: 'dryrun',
    label: '仅预览（不写库）',
    hint: '只解析并校验文件，给出将新增 / 更新 / 跳过的条数，不修改任何足迹。',
  },
  {
    value: 'skip',
    label: '跳过重复',
    hint: '已存在的足迹跳过，其余新增；单行失败不影响其他行。',
  },
  {
    value: 'overwrite',
    label: '覆盖重复（整体成功或整体回滚）',
    hint: '已存在的足迹用文件内容覆盖；任何一行校验失败都会整体回滚，不写入任何数据。',
  },
];

function validateFile(file: File): string | null {
  const name = file.name.toLowerCase();
  if (!name.endsWith('.json') && !name.endsWith('.xlsx')) {
    return '仅支持 .json 或 .xlsx 文件';
  }
  if (file.size > MAX_IMPORT_BYTES) {
    return '文件不能超过 10MB';
  }
  return null;
}

/**
 * 导入失败文案：400 原样展示后端 message（含行号与 overwrite 回滚说明）；
 * 403 单独说清账号不符；401 由 api/client 的全局拦截器登出跳转，这里不重复提示。
 */
function importFailureText(error: unknown): string | null {
  const status = getErrorStatus(error);
  if (status === 401) return null;
  if (status === 403) return '文件属于其他账号，不能导入当前账号。';
  if (error instanceof Error && error.message && error.message !== 'Network Error') {
    return error.message;
  }
  return '导入失败，请检查网络后重试。';
}

function ImportReportView({ report }: { report: ImportReport }) {
  const errors = report.errors ?? [];
  return (
    <div className="fpi-report" data-testid="import-report">
      {report.dryRun ? (
        <Alert
          type="info"
          showIcon
          message="预览，未写入"
          description="以下为按当前文件试算的结果，没有修改任何足迹。"
          data-testid="import-dryrun-notice"
        />
      ) : (
        <Alert type="success" showIcon message="导入完成" />
      )}
      <dl className="fpi-report-grid">
        <div className="fpi-report-item">
          <dt>总计</dt>
          <dd data-testid="import-report-total">{report.total}</dd>
        </div>
        <div className="fpi-report-item">
          <dt>新增</dt>
          <dd data-testid="import-report-created">{report.created}</dd>
        </div>
        <div className="fpi-report-item">
          <dt>更新</dt>
          <dd data-testid="import-report-updated">{report.updated}</dd>
        </div>
        <div className="fpi-report-item">
          <dt>跳过</dt>
          <dd data-testid="import-report-skipped">{report.skipped}</dd>
        </div>
      </dl>
      {errors.length > 0 ? (
        <div className="fpi-errors" data-testid="import-errors">
          <div className="fpi-errors-title">{errors.length} 行未通过：</div>
          <div className="fpi-errors-scroll">
            <table className="fpi-errors-table">
              <thead>
                <tr>
                  <th scope="col">行号</th>
                  <th scope="col">原因</th>
                </tr>
              </thead>
              <tbody>
                {errors.map((error) => (
                  <tr key={error.row}>
                    <td>第 {error.row} 行</td>
                    <td>{error.message}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      ) : null}
    </div>
  );
}

interface Props {
  open: boolean;
  onClose: () => void;
  /** 非 dryrun 的成功结果：调用方据此刷新列表 / 年份 / 时间线缓存 */
  onImported: (report: ImportReport) => void;
}

/** 足迹导入弹窗：选文件 → 选模式 → 提交 → 展示报告；文件不交给 antd 自己的上传通道 */
export default function ImportDialog({ open, onClose, onImported }: Props) {
  const [file, setFile] = useState<File | null>(null);
  const [fileError, setFileError] = useState<string | null>(null);
  const [mode, setMode] = useState<ImportMode>('dryrun');
  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState<string | null>(null);
  const [report, setReport] = useState<ImportReport | null>(null);

  // 关闭即复位：下次打开必然从「未选文件 + dryrun」开始，避免沿用上一份文件的状态
  const close = () => {
    if (submitting) return;
    setFile(null);
    setFileError(null);
    setMode('dryrun');
    setSubmitError(null);
    setReport(null);
    onClose();
  };

  const modeOption = MODE_OPTIONS.find((option) => option.value === mode) ?? MODE_OPTIONS[0];
  const fileList: UploadFile[] = file
    ? [{ uid: 'import-file', name: file.name, status: 'done' }]
    : [];

  const pickFile = (selected: File) => {
    const problem = validateFile(selected);
    if (problem) {
      setFile(null);
      setFileError(problem);
      setReport(null);
      return;
    }
    setFile(selected);
    setFileError(null);
    setSubmitError(null);
    // 报告属于上一份文件：换文件后先清空，避免把旧计数当成新文件的结果
    setReport(null);
  };

  const submit = async () => {
    if (!file || submitting) return;
    setSubmitting(true);
    setSubmitError(null);
    setReport(null);
    try {
      const result = await importFootprints(file, mode);
      setReport(result);
      if (!result.dryRun) onImported(result);
    } catch (error: unknown) {
      const text = importFailureText(error);
      if (text) setSubmitError(text);
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <Modal
      title="导入足迹"
      open={open}
      onCancel={close}
      onOk={() => void submit()}
      okText={mode === 'dryrun' ? '开始预览' : '开始导入'}
      cancelText="取消"
      okButtonProps={{ disabled: !file }}
      cancelButtonProps={{ disabled: submitting }}
      confirmLoading={submitting}
      maskClosable={!submitting}
      keyboard={!submitting}
      closable={!submitting}
      width={560}
      destroyOnHidden
    >
      <div className="fpi">
        <p className="fpi-hint">
          支持本系统导出的 .json / .xlsx 文件，单文件
          ≤10MB；导入只作用于当前账号，照片不随文件重建。
        </p>
        <Upload
          accept=".json,.xlsx"
          maxCount={1}
          fileList={fileList}
          disabled={submitting}
          beforeUpload={(selected) => {
            // 只留文件、不上传：提交时自己用 FormData 走 api/footprint
            pickFile(selected);
            return false;
          }}
          onRemove={() => {
            setFile(null);
            setFileError(null);
            setReport(null);
            return true;
          }}
        >
          <Button icon={<UploadOutlined />} disabled={submitting}>
            选择文件
          </Button>
        </Upload>
        {fileError ? (
          <Alert type="error" showIcon message={fileError} data-testid="import-file-error" />
        ) : null}

        <div className="fpi-section">
          <div className="fpi-label">导入方式</div>
          <Radio.Group
            value={mode}
            disabled={submitting}
            onChange={(event) => {
              setMode(event.target.value as ImportMode);
              // 报告属于上一次提交的模式：换模式后先清空，避免把旧结果当成新模式的
              setReport(null);
              setSubmitError(null);
            }}
          >
            <Space direction="vertical" size={6}>
              {MODE_OPTIONS.map((option) => (
                <Radio key={option.value} value={option.value}>
                  {option.label}
                </Radio>
              ))}
            </Space>
          </Radio.Group>
          <p className="fpi-mode-hint">{modeOption.hint}</p>
        </div>

        {submitError ? (
          <Alert type="error" showIcon message={submitError} data-testid="import-error" />
        ) : null}

        {report ? <ImportReportView report={report} /> : null}
      </div>
    </Modal>
  );
}
