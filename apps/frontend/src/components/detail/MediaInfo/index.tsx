import { Typography } from 'antd';

import { useStyles } from './styles';

import type { DetailData } from '@/types';

interface MediaInfoProps {
    detail: DetailData;
}

export default function MediaInfo({ detail }: MediaInfoProps) {
    const { styles } = useStyles();
    return (
        <section className={styles.wrapper} aria-label="影片资料">
            <h2 className={styles.header}>剧情简介</h2>
            <Typography.Paragraph className={styles.overview} ellipsis={{ rows: 3, expandable: 'collapsible', symbol: (expanded) => (expanded ? '收起' : '展开') }}>
                {detail.vod_content?.trim() || '暂无剧情简介'}
            </Typography.Paragraph>
            <dl className={styles.credits}>
                {detail.vod_director && (
                    <div>
                        <dt>导演</dt>
                        <dd>{detail.vod_director}</dd>
                    </div>
                )}
                {detail.vod_actor && (
                    <div>
                        <dt>主演</dt>
                        <dd>
                            <Typography.Paragraph ellipsis={{ rows: 2, expandable: 'collapsible', symbol: (expanded) => (expanded ? '收起' : '展开全部') }}>{detail.vod_actor}</Typography.Paragraph>
                        </dd>
                    </div>
                )}
            </dl>
        </section>
    );
}
