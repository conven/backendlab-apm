CREATE TABLE IF NOT EXISTS item(id INT PRIMARY KEY, name VARCHAR(50), price INT);
MERGE INTO item KEY(id) VALUES (1,'apple',100),(2,'banana',200),(3,'cherry',300),(4,'grape',400),(5,'melon',500),(6,'peach',600);
