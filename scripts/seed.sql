-- Enable UUID generation
CREATE EXTENSION IF NOT EXISTS pgcrypto;


-- Products table
CREATE TABLE IF NOT EXISTS products (
id UUID PRIMARY KEY,
title TEXT NOT NULL,
brand TEXT,
category TEXT,
price NUMERIC(10,2),
rating FLOAT,
popularity INT,
updated_at TIMESTAMP NOT NULL DEFAULT now(),
description TEXT,
attributes JSONB
);


-- Some lookup arrays for synthetic data
WITH params AS (
SELECT
ARRAY['Apple','Samsung','Sony','LG','Dell','HP','Lenovo','Asus','Acer','Nike','Adidas','Bose','Canon','Nikon'] AS brands,
ARRAY['phones','tv','laptops','headphones','cameras','wearables','appliances','shoes'] AS cats
)
INSERT INTO products (id,title,brand,category,price,rating,popularity,updated_at,description,attributes)
SELECT
gen_random_uuid(),
'Product ' || i,
(SELECT brands[1 + floor(random()*array_length(brands,1))::int] FROM params),
(SELECT cats[1 + floor(random()*array_length(cats,1))::int] FROM params),
round((10 + random()*1990)::numeric, 2),
round((2 + random()*3)::numeric, 1),
floor(random()*10000)::int,
now() - (random()*interval '30 days'),
'Synthetic product #' || i || ' for search testing',
jsonb_build_object('color', (ARRAY['black','white','silver','blue','red'])[1 + floor(random()*5)::int],
'size', (ARRAY['s','m','l','xl'])[1 + floor(random()*4)::int])
FROM generate_series(1, 100000) AS g(i);