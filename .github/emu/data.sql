INSERT INTO mangas(_id,source,url,title,status,thumbnail_url,favorite,initialized,viewer,chapter_flags,cover_last_modified,date_added) VALUES
 (1,0,'Reading 1','Reading 1',1,NULL,1,1,0,0,0,1),(2,0,'Reading 2','Reading 2',1,NULL,1,1,0,0,0,1),
 (3,0,'Reading 3','Reading 3',1,NULL,1,1,0,0,0,1),(4,0,'Reading 4','Reading 4',1,NULL,1,1,0,0,0,1),
 (5,0,'New 5','New 5',1,NULL,1,1,0,0,0,1);
WITH RECURSIVE m(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM m WHERE i<4), c(j) AS (SELECT 1 UNION ALL SELECT j+1 FROM c WHERE j<3)
INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload)
 SELECT i*10+j,i,'Reading '||i||'/ch'||j||'.cbz','Chapter '||j,j=1,0,0,j,3-j,1,1 FROM m,c;
INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload) VALUES
 (51,5,'New 5/ch1.cbz','Chapter 1',0,0,0,1,0,strftime('%s','now')*1000,strftime('%s','now')*1000);
INSERT INTO history(chapter_id,last_read,time_read) VALUES
 (11,strftime('%s','now')*1000-1000,5),(22,strftime('%s','now')*1000-2000,5),(31,strftime('%s','now')*1000-3000,5),(42,strftime('%s','now')*1000-4000,5);

-- 1 to 3 have only their latest chapter left, 4 is a while back with chapters left, as are the online ones
UPDATE chapters SET read=1 WHERE manga_id IN (1,2,3) AND chapter_number<3;
UPDATE history SET last_read=last_read-86400000;
